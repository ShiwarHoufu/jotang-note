package com.wlf.ai.chat;

/** 评测时的检索方式。 */
public enum EvalMode {

    /** 直接用问题检索一次，把结果按原顺序拼进用户消息。 */
    FORCED,

    /** 模型自己决定是否检索、检索什么。 */
    TOOL
}
