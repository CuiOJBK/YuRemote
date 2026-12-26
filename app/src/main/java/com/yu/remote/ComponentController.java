package com.yu.remote;

import android.view.View;

import org.json.JSONObject;

/**
 * 绿组件控制器契约（方案 B §4.3）：生命周期由 ComponentHost 驱动，全部回调在主线程。
 * 实现只在自己的 root 内按 comp_*_ 前缀 id 查找控件；onDetach 须解绑监听、清空引用。
 */
interface ComponentController {

    /** 在 root（组件片段根 View）内绑定控件、设监听、做初始渲染。 */
    void onAttach(HostEnv env, View root);

    /** 每轮状态分发：成功 payload!=null & error==null；失败 payload==null & error==消息；baseUrl 为当前地址。 */
    void onState(JSONObject payload, String error, String baseUrl);

    /** 宿主页面生命周期透传。 */
    void onResume();

    void onPause();

    /** 移除/重装/页面销毁时调用：解绑监听、清空 View 引用与临时对象。 */
    void onDetach();
}
