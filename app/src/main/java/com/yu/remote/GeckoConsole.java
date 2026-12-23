package com.yu.remote;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.net.Uri;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.FrameLayout;

import org.mozilla.geckoview.AllowOrDeny;
import org.mozilla.geckoview.GeckoResult;
import org.mozilla.geckoview.GeckoRuntime;
import org.mozilla.geckoview.GeckoSession;
import org.mozilla.geckoview.GeckoSessionSettings;
import org.mozilla.geckoview.GeckoView;
import org.mozilla.geckoview.WebRequestError;

/**
 * 内置 GeckoView 内核承载网页控制台（方案 A：系统 WebView < Chromium 90 时替换内核）。
 *
 * 只在 API >= 26 且 APK 打包了 GeckoView 时才由 WebConsoleActivity 实例化（反射探测类存在性）。
 * GeckoView 162 已移除 evaluateJS，JS 侧信号全部改为事件驱动：
 *   - 激活流程：NavigationDelegate.onLocationChange（?activation=1）+ ContentDelegate.onTitleChange（设备激活）
 *   - 页面错误：NavigationDelegate.onLoadError
 *   - JS 对话框：PromptDelegate（alert / confirm / prompt）
 */
final class GeckoConsole {

    interface Listener {
        /** 同源校验：返回 true 才允许加载。 */
        boolean isAllowedUrl(String url);

        void onPageStart(String url);

        void onProgress(int progress);

        void onPageFinished(boolean success);

        void onLocation(String url);

        void onTitle(String title);

        void onError(String message);

        void onBlocked(String url);
    }

    private final Activity activity;
    private final Listener listener;
    private final GeckoSession session;
    private final GeckoView view;
    private boolean canGoBack;

    GeckoConsole(Activity activity, ViewGroup container, Listener listener) {
        this.activity = activity;
        this.listener = listener;

        view = new GeckoView(activity);
        view.setBackgroundColor(ThemeKit.color(activity, R.attr.yu_bg));
        container.addView(view, 0, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        GeckoSessionSettings settings = new GeckoSessionSettings.Builder()
                .viewportMode(GeckoSessionSettings.VIEWPORT_MODE_MOBILE)
                .userAgentMode(GeckoSessionSettings.USER_AGENT_MODE_MOBILE)
                .allowJavascript(true)
                .build();
        session = new GeckoSession(settings);
        session.setProgressDelegate(new GeckoSession.ProgressDelegate() {
            @Override
            public void onPageStart(GeckoSession s, String url) {
                listener.onPageStart(url);
            }

            @Override
            public void onPageStop(GeckoSession s, boolean success) {
                listener.onPageFinished(success);
            }

            @Override
            public void onProgressChange(GeckoSession s, int progress) {
                listener.onProgress(progress);
            }
        });
        session.setNavigationDelegate(new GeckoSession.NavigationDelegate() {
            @Override
            public GeckoResult<AllowOrDeny> onLoadRequest(GeckoSession s, LoadRequest request) {
                String uri = request.uri == null ? "" : request.uri;
                if (!isWebUrl(uri) || !listener.isAllowedUrl(uri)) {
                    listener.onBlocked(uri);
                    return GeckoResult.fromValue(AllowOrDeny.DENY);
                }
                if (request.target == TARGET_WINDOW_NEW) {
                    // 与 WebView 版一致：不开新窗口，同源链接在当前会话打开
                    session.loadUri(uri);
                    return GeckoResult.fromValue(AllowOrDeny.DENY);
                }
                return null; // 允许默认处理
            }

            @Override
            public void onLocationChange(GeckoSession s, String url,
                                         java.util.List<GeckoSession.PermissionDelegate.ContentPermission> perms,
                                         Boolean isTopLevel) {
                listener.onLocation(url);
            }

            @Override
            public void onCanGoBack(GeckoSession s, boolean value) {
                canGoBack = value;
            }

            @Override
            public GeckoResult<String> onLoadError(GeckoSession s, String uri, WebRequestError error) {
                listener.onError(describe(error));
                return null; // 使用 GeckoView 默认错误页（原生状态面板会盖在上面）
            }
        });
        session.setContentDelegate(new GeckoSession.ContentDelegate() {
            @Override
            public void onTitleChange(GeckoSession s, String title) {
                listener.onTitle(title);
            }
        });
        session.setPromptDelegate(new GeckoSession.PromptDelegate() {
            @Override
            public GeckoResult<PromptResponse> onAlertPrompt(GeckoSession s, final AlertPrompt prompt) {
                final GeckoResult<PromptResponse> result = new GeckoResult<PromptResponse>();
                if (activity.isFinishing()) {
                    result.complete(prompt.dismiss());
                    return result;
                }
                new AlertDialog.Builder(activity)
                        .setTitle(titleOf(prompt.title, "提示"))
                        .setMessage(prompt.message == null ? "" : prompt.message)
                        .setPositiveButton("确定", new DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(DialogInterface dialog, int which) {
                                result.complete(prompt.dismiss());
                            }
                        })
                        .setOnCancelListener(new DialogInterface.OnCancelListener() {
                            @Override
                            public void onCancel(DialogInterface dialog) {
                                result.complete(prompt.dismiss());
                            }
                        })
                        .show();
                return result;
            }

            @Override
            public GeckoResult<PromptResponse> onButtonPrompt(GeckoSession s, final ButtonPrompt prompt) {
                final GeckoResult<PromptResponse> result = new GeckoResult<PromptResponse>();
                if (activity.isFinishing()) {
                    result.complete(prompt.dismiss());
                    return result;
                }
                new AlertDialog.Builder(activity)
                        .setTitle(titleOf(prompt.title, "确认"))
                        .setMessage(prompt.message == null ? "" : prompt.message)
                        .setPositiveButton("确定", new DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(DialogInterface dialog, int which) {
                                result.complete(prompt.confirm(ButtonPrompt.Type.POSITIVE));
                            }
                        })
                        .setNegativeButton("取消", new DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(DialogInterface dialog, int which) {
                                result.complete(prompt.confirm(ButtonPrompt.Type.NEGATIVE));
                            }
                        })
                        .setOnCancelListener(new DialogInterface.OnCancelListener() {
                            @Override
                            public void onCancel(DialogInterface dialog) {
                                result.complete(prompt.dismiss());
                            }
                        })
                        .show();
                return result;
            }

            @Override
            public GeckoResult<PromptResponse> onChoicePrompt(GeckoSession s,
                                                              final ChoicePrompt prompt) {
                final GeckoResult<PromptResponse> result = new GeckoResult<PromptResponse>();
                if (activity.isFinishing()) {
                    result.complete(prompt.dismiss());
                    return result;
                }
                // 网页里的 <select> 在 GeckoView 中走 ChoicePrompt；不实现时默认直接取消，
                // 表现就是下拉列表点不开/选不了。这里用原生 AlertDialog 承载选项。
                final ChoicePrompt.Choice[] choices = prompt.choices;
                if (choices == null || choices.length == 0) {
                    result.complete(prompt.dismiss());
                    return result;
                }
                final CharSequence[] labels = new CharSequence[choices.length];
                final boolean[] checked = new boolean[choices.length];
                int selectedIndex = -1;
                for (int i = 0; i < choices.length; i++) {
                    ChoicePrompt.Choice choice = choices[i];
                    String label = choice.label == null ? "" : choice.label;
                    labels[i] = choice.disabled ? label + "（不可用）" : label;
                    checked[i] = choice.selected;
                    if (choice.selected) {
                        selectedIndex = i;
                    }
                }
                AlertDialog.Builder builder = new AlertDialog.Builder(activity)
                        .setTitle(titleOf(prompt.title, "选择"))
                        .setOnCancelListener(new DialogInterface.OnCancelListener() {
                            @Override
                            public void onCancel(DialogInterface dialog) {
                                result.complete(prompt.dismiss());
                            }
                        });
                // type: 1=单选菜单 2=多选 3=菜单；普通 <select> 为单选。
                android.util.Log.w("GeckoChoice", "type=" + prompt.type
                        + " choices=" + (choices == null ? 0 : choices.length));
                // ChoicePrompt.Type: MENU=1, SINGLE=2, MULTIPLE=3
                final boolean multiple = prompt.type == 3;
                if (multiple) {
                    builder.setMultiChoiceItems(labels, checked,
                            new DialogInterface.OnMultiChoiceClickListener() {
                                @Override
                                public void onClick(DialogInterface dialog, int which, boolean isChecked) {
                                    checked[which] = isChecked;
                                }
                            });
                } else {
                    builder.setSingleChoiceItems(labels, selectedIndex,
                            new DialogInterface.OnClickListener() {
                                @Override
                                public void onClick(DialogInterface dialog, int which) {
                                    ChoicePrompt.Choice choice = choices[which];
                                    if (choice != null && !choice.disabled) {
                                        result.complete(prompt.confirm(choice));
                                        dialog.dismiss();
                                    }
                                }
                            });
                }
                builder.setNegativeButton("取消", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        result.complete(prompt.dismiss());
                    }
                });
                if (multiple) {
                    builder.setPositiveButton("确定", new DialogInterface.OnClickListener() {
                        @Override
                        public void onClick(DialogInterface dialog, int which) {
                            java.util.List<ChoicePrompt.Choice> picked =
                                    new java.util.ArrayList<ChoicePrompt.Choice>();
                            for (int i = 0; i < choices.length; i++) {
                                if (checked[i] && !choices[i].disabled) {
                                    picked.add(choices[i]);
                                }
                            }
                            result.complete(prompt.confirm(picked.toArray(new ChoicePrompt.Choice[0])));
                        }
                    });
                }
                builder.show();
                return result;
            }

            @Override
            public GeckoResult<PromptResponse> onTextPrompt(GeckoSession s, final TextPrompt prompt) {
                final GeckoResult<PromptResponse> result = new GeckoResult<PromptResponse>();
                if (activity.isFinishing()) {
                    result.complete(prompt.dismiss());
                    return result;
                }
                final EditText input = new EditText(activity);
                input.setSingleLine(true);
                input.setText(prompt.defaultValue == null ? "" : prompt.defaultValue);
                new AlertDialog.Builder(activity)
                        .setTitle(titleOf(prompt.title, "输入"))
                        .setMessage(prompt.message == null ? "" : prompt.message)
                        .setView(input)
                        .setPositiveButton("确定", new DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(DialogInterface dialog, int which) {
                                result.complete(prompt.confirm(input.getText().toString()));
                            }
                        })
                        .setNegativeButton("取消", new DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(DialogInterface dialog, int which) {
                                result.complete(prompt.dismiss());
                            }
                        })
                        .setOnCancelListener(new DialogInterface.OnCancelListener() {
                            @Override
                            public void onCancel(DialogInterface dialog) {
                                result.complete(prompt.dismiss());
                            }
                        })
                        .show();
                return result;
            }
        });

        session.open(GeckoRuntime.getDefault(activity));
        view.setSession(session);
    }

    void load(String url) {
        session.loadUri(url);
    }

    boolean canGoBack() {
        return canGoBack;
    }

    void goBack() {
        session.goBack();
    }

    void setActive(boolean active) {
        try {
            session.setActive(active);
        } catch (Throwable ignored) {
            // 会话可能已关闭
        }
    }

    void destroy() {
        try {
            view.releaseSession();
        } catch (Throwable ignored) {
            // 尽力而为
        }
        try {
            session.close();
        } catch (Throwable ignored) {
            // 尽力而为
        }
    }

    private static String titleOf(String title, String fallback) {
        return title == null || title.trim().isEmpty() ? fallback : title;
    }

    private static boolean isWebUrl(String url) {
        String scheme = Uri.parse(url).getScheme();
        scheme = scheme == null ? "" : scheme.toLowerCase();
        return "http".equals(scheme) || "https".equals(scheme);
    }

    /** 把 GeckoView 的错误码翻译成人话（与 WebView 版 describe() 对齐）。 */
    private static String describe(WebRequestError error) {
        if (error == null) {
            return "网络错误";
        }
        switch (error.code) {
            case WebRequestError.ERROR_MALFORMED_URI:
                return "地址格式不正确";
            case WebRequestError.ERROR_NET_TIMEOUT:
                return "连接超时，设备可能未开机或在其他网段";
            case WebRequestError.ERROR_UNKNOWN_HOST:
                return "无法解析设备地址";
            case WebRequestError.ERROR_CONNECTION_REFUSED:
                return "设备拒绝连接，请确认控制台服务已启动";
            case WebRequestError.ERROR_OFFLINE:
                return "网络不可用";
            case WebRequestError.ERROR_NET_RESET:
                return "连接被重置";
            default:
                return "错误码 " + error.code;
        }
    }
}
