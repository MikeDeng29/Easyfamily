package com.easyfamily.common.exception;

import java.util.Map;

import static java.util.Map.entry;

public final class ClientErrorMapper {

    private static final ErrorView DEFAULT_ERROR =
            new ErrorView("BIZ_ERROR", "请求暂时无法处理，请稍后重试");

    private static final Map<String, ErrorView> BUSINESS_ERROR_MAPPING = Map.ofEntries(
            entry("INVALID_CAPTCHA_TOKEN", new ErrorView("AUTH_FAILED", "人机校验已失效，请重新验证")),
            entry("CAPTCHA_REQUIRED", new ErrorView("CAPTCHA_REQUIRED", "检测到频繁请求，请完成滑动验证后重试")),
            entry("CAPTCHA_CHALLENGE_NOT_FOUND", new ErrorView("AUTH_FAILED", "滑动验证码不存在，请刷新后重试")),
            entry("CAPTCHA_CHALLENGE_ALREADY_USED", new ErrorView("AUTH_FAILED", "滑动验证码已使用，请重新获取")),
            entry("CAPTCHA_CHALLENGE_EXPIRED", new ErrorView("AUTH_FAILED", "滑动验证码已过期，请重新获取")),
            entry("CAPTCHA_SLIDE_VERIFY_FAILED", new ErrorView("AUTH_FAILED", "滑动验证失败，请重试")),
            entry("CAPTCHA_RISK_DETECTED", new ErrorView("AUTH_FAILED", "验证行为异常，请重试")),
            entry("SMS_SEND_FAILED", new ErrorView("SERVICE_UNAVAILABLE", "短信发送失败，请稍后重试")),
            entry("SMS_SEND_ERROR", new ErrorView("SERVICE_UNAVAILABLE", "短信服务暂不可用，请稍后重试")),
            entry("INVALID_SMS_CODE", new ErrorView("AUTH_FAILED", "短信验证码错误或已过期")),
            entry("INVALID_ADMIN_CREDENTIALS", new ErrorView("AUTH_FAILED", "账号或密码错误")),
            entry("TOKEN_REVOKED", new ErrorView("AUTH_FAILED", "登录状态已失效，请重新登录")),
            entry("INVALID_REFRESH_TOKEN", new ErrorView("AUTH_FAILED", "登录状态已过期，请重新登录")),
            entry("UNAUTHORIZED", new ErrorView("UNAUTHORIZED", "请先登录")),
            entry("PHONE_ALREADY_BOUND", new ErrorView("PHONE_ERROR", "该手机号已绑定")),
            entry("PHONE_NOT_FOUND", new ErrorView("PHONE_ERROR", "手机号不存在")),
            entry("PRIMARY_PHONE_CANNOT_UNBIND", new ErrorView("PHONE_ERROR", "主手机号不可解绑")),
            entry("PHONE_NOT_BOUND_TO_USER", new ErrorView("PHONE_ERROR", "该手机号未绑定到当前账号")),
            entry("FAMILY_MEMBER_NOT_FOUND", new ErrorView("BIZ_ERROR", "家庭成员不存在")),
            entry("FAMILY_MEMBER_PHONE_EXISTS", new ErrorView("BIZ_ERROR", "该手机号已存在于家庭成员列表")),
            entry("QUOTA_EXCEEDED", new ErrorView("QUOTA_EXCEEDED", "查询额度已用完，请明日再试")),
            entry("INVALID_PROVIDER_KEY", new ErrorView("SERVICE_UNAVAILABLE", "查询服务配置异常，请稍后再试")),
            entry("PROVIDER_CIRCUIT_OPEN", new ErrorView("SERVICE_UNAVAILABLE", "查询服务繁忙，请稍后再试")),
            entry("PROVIDER_TIMEOUT", new ErrorView("SERVICE_UNAVAILABLE", "查询超时，请稍后重试")),
            entry("PROVIDER_UNAVAILABLE", new ErrorView("SERVICE_UNAVAILABLE", "查询服务暂不可用，请稍后再试")),
            entry("ALIYUN_MARKET_HTTP_ERROR", new ErrorView("SERVICE_UNAVAILABLE", "第三方查询服务异常，请稍后重试")),
            entry("ALIYUN_MARKET_CALL_ERROR", new ErrorView("SERVICE_UNAVAILABLE", "第三方查询服务调用失败，请稍后重试")),
            entry("ALIYUN_MARKET_CONFIG_MISSING", new ErrorView("SERVICE_UNAVAILABLE", "查询服务配置不完整，请联系管理员")),
            entry("BILL_NOT_FOUND", new ErrorView("BIZ_ERROR", "账单不存在或无权操作")),
            entry("BILL_INVALID_DATE", new ErrorView("INVALID_PARAM", "日期格式错误，请使用 yyyy-MM-dd")),
            entry("BILL_INVALID_MONTH", new ErrorView("INVALID_PARAM", "月份格式错误，请使用 yyyy-MM")),
            entry("MEMORY_NOT_FOUND", new ErrorView("BIZ_ERROR", "记忆不存在或无权操作")),
            entry("INVALID_BUTLER_NAME", new ErrorView("INVALID_PARAM", "管家名称长度需在1-10个字符之间")),
            entry("INVALID_BUTLER_AVATAR_ID", new ErrorView("INVALID_PARAM", "管家头像编号必须在1-8之间")),
            entry("INVALID_BUTLER_PERSONA", new ErrorView("INVALID_PARAM", "管家语气只能是 warm/strict/humorous 之一")),
            entry("MENU_INVALID_DATE", new ErrorView("INVALID_PARAM", "日期格式错误，请使用 yyyy-MM-dd")),
            entry("MENU_INVALID_MEAL_TYPE", new ErrorView("INVALID_PARAM", "餐次只能是早餐、午餐或晚餐")),
            entry("MENU_INVALID_DISH_NAME", new ErrorView("INVALID_PARAM", "菜名长度需在1-100个字符之间")),
            entry("MENU_ITEM_NOT_FOUND", new ErrorView("BIZ_ERROR", "菜品不存在或无权操作")),
            entry("FINANCE_ACCESS_DENIED", new ErrorView("FINANCE_ACCESS_DENIED", "无家庭财务访问权限")),
            entry("FAMILY_NOT_FOUND", new ErrorView("FAMILY_NOT_FOUND", "家庭不存在或你不在这个家庭")),
            entry("FAMILY_HEAD_REQUIRED", new ErrorView("FAMILY_FORBIDDEN", "只有户主可以操作")),
            entry("FAMILY_EDIT_FORBIDDEN", new ErrorView("FAMILY_FORBIDDEN", "只能修改自己的信息")),
            entry("FAMILY_HEAD_CANNOT_LEAVE", new ErrorView("FAMILY_INVALID", "户主需要先转让户主才能退出")),
            entry("FAMILY_CANNOT_REMOVE_HEAD", new ErrorView("FAMILY_INVALID", "不能移除户主")),
            entry("FAMILY_TRANSFER_INVALID", new ErrorView("FAMILY_INVALID", "只能转让给已加入且使用 App 的家人")),
            entry("FAMILY_CHILD_CONSENT_REQUIRED", new ErrorView("FAMILY_INVALID", "添加孩子需要监护人同意")),
            entry("FAMILY_INVALID_NAME", new ErrorView("INVALID_PARAM", "名称或选项不合法")),
            entry("FAMILY_INVALID_PHONE", new ErrorView("INVALID_PARAM", "手机号格式不正确")),
            entry("FAMILY_ALREADY_MEMBER", new ErrorView("FAMILY_ALREADY_MEMBER", "你已经在这个家庭里了")),
            entry("INVITE_NOT_FOUND", new ErrorView("INVITE_INVALID", "邀请不存在")),
            entry("INVITE_EXPIRED", new ErrorView("INVITE_INVALID", "邀请已过期，请让户主重新邀请")),
            entry("INVITE_USED", new ErrorView("INVITE_INVALID", "邀请已失效")),
            entry("DIET_INVALID", new ErrorView("INVALID_PARAM", "忌口或过敏每项1-10个字，最多20项")),
            entry("DIET_CONSENT_REQUIRED", new ErrorView("DIET_CONSENT_REQUIRED", "保存忌口和过敏信息需要你的同意")),
            entry("MENU_INVALID_CITY", new ErrorView("INVALID_PARAM", "城市或口味不合法")),
            entry("MEAL_CHANGE_INVALID", new ErrorView("INVALID_PARAM", "临时变化填写不完整")),
            entry("MEAL_CHANGE_NOT_FOUND", new ErrorView("BIZ_ERROR", "临时变化不存在")),
            entry("MEAL_PAST", new ErrorView("MEAL_PAST", "这餐已经过去了")),
            entry("MENU_ADJUSTMENT_NOT_FOUND", new ErrorView("BIZ_ERROR", "调整记录不存在或已撤销")),
            entry("MENU_SWAP_NOT_ALLOWED", new ErrorView("MENU_SWAP_NOT_ALLOWED", "家人加的菜不能换，可以删除")),
            entry("MENU_SWAP_LIMIT", new ErrorView("RATE_LIMITED", "今天换菜次数太多了，明天再试")),
            entry("RATE_LIMITED", new ErrorView("RATE_LIMITED", "操作太频繁，请稍后再试")),
            entry("MENU_GENERATING", new ErrorView("MENU_GENERATING", "菜单正在生成，请稍后刷新")),
            entry("MENU_GENERATE_FAILED", new ErrorView("MENU_GENERATE_FAILED", "菜单生成失败，请重试")),
            entry("MENU_WEEK_NOT_ALLOWED", new ErrorView("INVALID_PARAM", "只能生成本周或下周的菜单")),
            entry("MENU_UNDO_EXPIRED", new ErrorView("MENU_UNDO_EXPIRED", "已超过可撤销时间")),
            entry("MENU_CITY_NOT_SUPPORTED", new ErrorView("MENU_CITY_NOT_SUPPORTED", "暂不支持这个城市")),
            entry("DEVICE_ACTION_NOT_ALLOWED", new ErrorView("DEVICE_ACTION_NOT_ALLOWED", "请在手机上操作")),
            entry("DEVICE_MEMBER_REQUIRED", new ErrorView("DEVICE_MEMBER_REQUIRED", "请先选择“我是谁”")),
            entry("DEVICE_DATA_DISABLED", new ErrorView("DEVICE_DATA_DISABLED", "户主还没有为这台设备打开家庭数据")),
            entry("DEVICE_DATA_LOCKED", new ErrorView("DEVICE_DATA_LOCKED", "请输入设备密码")),
            entry("DEVICE_PIN_WRONG", new ErrorView("DEVICE_PIN_WRONG", "密码不对")),
            entry("DEVICE_PIN_LOCKED", new ErrorView("DEVICE_PIN_LOCKED", "输错次数太多，请 15 分钟后再试")),
            entry("DEVICE_PAIRING_INVALID", new ErrorView("DEVICE_PAIRING_INVALID", "绑定码无效或已过期"))
    );

    private ClientErrorMapper() {
    }

    public static ErrorView fromBusinessCode(String internalCode) {
        return BUSINESS_ERROR_MAPPING.getOrDefault(internalCode, DEFAULT_ERROR);
    }

    public record ErrorView(String code, String message) {
    }
}
