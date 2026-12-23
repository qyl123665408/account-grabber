package com.qyl.accountgrabber.recognition

/**
 * 通用登录 / 退出 / 账号切换词表与归一化（照《登录与账号切换通用适配参考》§4 固化）。
 * 站点无关：不依赖任何站点专属选择器。
 */
object AuthTexts {

    private val zeroWidth = Regex("[\\u200b\\u200c\\u200d\\ufeff]")
    private val spaces = Regex("[\\s\\u00a0\\u3000]+")

    /** 去零宽字符、全角空格归一、折叠空白并 trim */
    fun norm(s: String?): String {
        if (s.isNullOrEmpty()) return ""
        var t = zeroWidth.replace(s, "")
        t = spaces.replace(t, " ").trim()
        return t
    }

    /** 去空白并转小写后的紧凑形式，用于“登 录”这类带空格文案的稳定比较 */
    fun compact(s: String?): String = norm(s).replace(" ", "").lowercase()

    // §4.1 页面级“退出登录”标记（白名单，不含裸“退出 / 注销”）
    val PAGE_LOGOUT = listOf(
        "退出登录", "退出登陆", "退出帐号", "退出账号", "退出当前账号", "退出当前帐号",
        "退出此账号", "退出此帐号", "安全退出", "注销登录",
    )

    // §4.2 切换 / 更换账号入口
    val SWITCH_ACCOUNT = listOf(
        "切换账号", "切换帐号", "更换账号", "更换帐号", "账号切换", "帐号切换",
        "登录其他账号", "登录其他帐号", "使用其他账号登录", "使用其他帐号登录", "使用其他账号", "使用其他帐号",
    )

    val ADD_ACCOUNT = listOf("添加账号", "添加帐号", "新增账号", "新增帐号")

    val ACCOUNT_SECURITY = listOf("账号与安全", "帐号与安全", "账号安全", "帐号安全", "账号管理", "帐号管理", "安全中心")

    val SETTINGS = listOf("系统设置", "设置", "通用设置", "更多设置", "隐私设置")

    // §4.3 登录页（密码登录标签 / 登录按钮 / 登录入口 / 个人中心）
    val PASSWORD_TABS = listOf(
        "密码登录", "账号登录", "帐号登录", "账号密码登录", "帐号密码登录",
        "使用密码登录", "用密码登录", "用户名登录",
    )

    val VERIFY_LOGIN_TABS = listOf("验证码登录", "短信登录", "手机验证码登录", "快捷登录", "动态码登录")

    val LOGIN_SUBMIT = listOf("登录", "立即登录", "登入", "登录账号", "登录帐号", "确认登录", "安全登录")

    /** 登录按钮池需要剔除的“非提交”文案（切换标签 / 注册 / 找回密码 / 第三方登录等） */
    val SUBMIT_EXCLUDE = listOf(
        "注册", "验证码", "短信", "动态码", "快捷", "其他方式", "其他帐号登录", "其他账号登录",
        "忘记密码", "找回密码", "找回帐号", "找回账号", "扫一扫", "二维码",
        "密码登录", "账号登录", "帐号登录", "游客",
        // 实测站点登录页有“切换为手机登录”红字链接，文案含“登录”，必须排除，否则登录按钮不唯一
        "切换为", "手机登录", "切换登录", "其他登录",
    )

    val ME_TABS = listOf("我", "我的")

    // §2.3 / §5.5 确认按钮白名单
    val CONFIRM_WORDS = listOf(
        "退出登录", "退出登陆", "确认退出", "确定退出", "确认切换", "确定切换", "确定", "确认", "退出", "切换",
    )

    // §4.4 绝对禁止点击的危险文案（对退出/切换/确认按钮一票否决）
    val FORBIDDEN = listOf(
        "注销账号", "注销帐号", "注销账户", "删除账号", "删除帐号", "删除账户",
        "解绑手机", "解绑邮箱", "解绑手机号", "修改密码", "重置密码", "找回密码", "实名认证",
        // 实测站点系统设置页有“密码修改 / 找回帐号”（词序与常见写法相反），同样必须排除
        "密码修改", "找回帐号", "找回账号", "忘记密码", "修改帐户密码", "修改账户密码", "帐户密码", "账户密码",
        "退出应用", "关闭", "取消", "返回",
    )

    /** 页面级退出/切换判断时额外禁止的裸词（白名单已不含裸“退出/注销”，这里兜底防止误配） */
    val BARE_FORBIDDEN = listOf("退出", "注销")

    // §6 验证码 / 滑块 / 协议 / 短信二次验证
    val CHALLENGE_TEXTS = listOf(
        "验证码", "图形验证", "滑块", "滑动验证", "拖动滑块", "请完成验证", "安全验证",
        "短信验证", "人机验证", "向右滑动", "完成拼图", "点击验证",
    )

    val AGREEMENT_KEYWORDS = listOf("同意", "已阅读", "请阅读", "协议", "隐私政策", "用户协议")

    val LOGIN_ERROR_TEXTS = listOf(
        "密码错误", "账号或密码错误", "帐号或密码错误", "密码不正确", "用户名或密码错误",
        "登录失败", "账号不存在", "帐号不存在", "用户不存在", "账号已被锁定", "帐号已被锁定", "账号被冻结",
    )

    /** 未登录态提示语（登录成功兜底判断用） */
    val LOGGED_OUT_HINTS = listOf("请登录", "请先登录", "未登录", "你还没登录", "您还未登录", "登录后查看", "登录后可见")

    /** 页面级退出按钮判定里允许排除的栏位容器（文档：退出登录通常在“我的”页列表而非顶/底栏） */
    val BAR_HINTS = listOf("header", "nav", "footer", "topbar", "tabbar", "bottombar", "bottom-nav")

    fun containsAny(text: String, words: List<String>): Boolean {
        val c = compact(text)
        if (c.isEmpty()) return false
        return words.any { val w = compact(it); w.isNotEmpty() && c.contains(w) }
    }

    /** 节点可见文案：text、label，以及 input 按钮的 value */
    fun visibleText(node: com.qyl.accountgrabber.model.PageNode): String {
        val t = norm(node.text)
        if (t.isNotEmpty()) return t
        val l = norm(node.label)
        if (l.isNotEmpty()) return l
        return if (node.tag == "input") norm(node.inputValue) else ""
    }

    fun isForbidden(text: String): Boolean = containsAny(text, FORBIDDEN)
}