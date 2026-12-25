"""历史关键词路由，仅供 --rules-only 离线对照。线上 Agent 不引用此模块。"""

from dataclasses import dataclass

from app.config import config


@dataclass(frozen=True)
class RuleDecision:
    """旧版关键词预测，只用于复现历史规则覆盖率和误判。"""

    route: str
    reason: str
    tool_hint: str | None = None


_TICKET_QUERY_KEYWORDS = (
    "工单", "ticket", "tickets",
)
_TICKET_QUERY_INTENT_KEYWORDS = (
    "查询", "查一下", "查找", "搜索", "筛选", "看看", "有哪些", "有没有", "最近",
)
_WEB_SEARCH_SIGNAL_KEYWORDS = (
    "最近", "最新", "今天", "今日", "新闻", "消息", "资讯", "动态", "热点", "热搜", "网上", "网络", "互联网",
    "外部", "当前", "现在",
)
_WEB_SEARCH_TOPIC_KEYWORDS = (
    "ai", "人工智能", "openai", "chatgpt", "llm", "大模型", "模型", "科技", "发布", "版本", "产品",
    "公司", "行业",
)
_INTERNAL_ACCESS_SUBJECT_KEYWORDS = (
    "工作台", "账号", "登录", "权限", "认证", "验证码", "密码", "vpn",
)
_INTERNAL_ACCESS_POLICY_KEYWORDS = (
    "公司网络", "网络外", "外访问", "访问", "申请", "锁定", "恢复", "收不到", "负责人", "审批", "先做什么",
    "怎么办",
)
_REFUND_POLICY_SUBJECT_KEYWORDS = (
    "退款", "售后", "退回",
)
_REFUND_POLICY_SIGNAL_KEYWORDS = (
    "超过", "二十四小时", "24小时", "处理中", "不到账", "未到账", "异常", "怎么办", "如何处理",
)
_MULTIMODAL_ASSET_KEYWORDS = (
    "图片", "截图", "照片", "图像", "画面", "封面", "证件", "页面图", "视频帧", "关键帧", "视频里", "图里",
    "截图里", "图中", "图上",
)
_MULTIMODAL_ASSET_HISTORY_KEYWORDS = (
    "之前", "上次", "刚才", "历史", "上传", "发过", "找一下", "查找", "包含",
)
# 这些词只表示可能需要额外判断，不能仅凭它们强制选知识库或双路。
_POLICY_OR_COMPARISON_KEYWORDS = (
    "制度", "规范", "规定", "政策", "规则", "标准", "流程", "手册", "合规",
    "结合", "对照", "对比", "依据", "判断", "审批", "要求",
)


def match_route_rule(message: str, *, has_recent_knowledge: bool = False) -> RuleDecision | None:
    """根据问题 message 和已有证据标记返回旧路由，未命中或需要模型看证据时返回 None。"""
    decision = _classify_high_confidence_source_route(message.strip())
    if decision and decision.route == "rag" and config.rag_context_reuse_enabled and has_recent_knowledge:
        return None
    return decision


def _is_ticket_business_query(message: str) -> bool:
    """检查问题是否有工单查询意图，单独提及状态或优先级不代表要查询。"""
    lowered = message.lower()
    has_ticket_keyword = any(keyword in lowered for keyword in _TICKET_QUERY_KEYWORDS)
    has_query_intent = any(keyword in lowered for keyword in _TICKET_QUERY_INTENT_KEYWORDS)
    return has_ticket_keyword and has_query_intent


def _is_external_web_search_query(message: str) -> bool:
    """判断用户问题是否属于外部实时信息查询，命中时应跳过 RAG 并交给 web_search 工具。"""
    lowered = message.lower()
    has_realtime_signal = any(keyword in lowered for keyword in _WEB_SEARCH_SIGNAL_KEYWORDS)
    has_external_topic = any(keyword in lowered for keyword in _WEB_SEARCH_TOPIC_KEYWORDS)
    return has_realtime_signal and has_external_topic


def _is_internal_access_policy_query(message: str) -> bool:
    """判断用户问题是否属于企业账号、登录、VPN、工作台访问或权限制度查询。"""
    lowered = message.lower()
    compacted = lowered.replace(" ", "")
    if "工作台" in compacted and any(keyword in compacted for keyword in ["公司网络外", "网络外", "外部访问", "外访问"]):
        return True
    has_internal_subject = any(keyword in lowered for keyword in _INTERNAL_ACCESS_SUBJECT_KEYWORDS)
    has_policy_signal = any(keyword in lowered for keyword in _INTERNAL_ACCESS_POLICY_KEYWORDS)
    return has_internal_subject and has_policy_signal


def _is_refund_policy_query(message: str) -> bool:
    """判断用户问题是否属于企业退款或售后处理规范查询。"""
    lowered = message.lower()
    has_refund_subject = any(keyword in lowered for keyword in _REFUND_POLICY_SUBJECT_KEYWORDS)
    has_policy_signal = any(keyword in lowered for keyword in _REFUND_POLICY_SIGNAL_KEYWORDS)
    return has_refund_subject and has_policy_signal


def _classify_high_confidence_source_route(message: str) -> RuleDecision | None:
    """只为本轮意图明确的问题返回快捷路由，多个来源可能同时适用时交给模型。"""
    visual = any(keyword in message for keyword in _MULTIMODAL_ASSET_KEYWORDS)
    ticket = _is_ticket_business_query(message)
    access = _is_internal_access_policy_query(message)
    refund = _is_refund_policy_query(message)
    if (visual or ticket) and any(keyword in message for keyword in _POLICY_OR_COMPARISON_KEYWORDS):
        return None
    if visual:
        # 先排除与业务查询、内部知识的冲突，不能由规则的排列顺序决定只查哪一路。
        refers_to_history = any(word in message for word in _MULTIMODAL_ASSET_HISTORY_KEYWORDS)
        if ticket or access or refund or not refers_to_history:
            return None
        return RuleDecision(
            route="multimodal",
            reason="问题在查找或追问历史视觉附件资源",
        )
    if ticket:
        return RuleDecision(
            route="tool",
            tool_hint="search_tickets",
            reason="问题是工单业务数据查询，应跳过知识库检索并优先使用 search_tickets 工具",
        )
    if access:
        return RuleDecision(
            route="rag",
            reason="问题涉及企业账号登录、VPN、工作台访问或权限制度，应检索企业内部知识库",
        )
    if refund:
        return RuleDecision(
            route="rag",
            reason="问题涉及企业退款或售后处理规范，应检索企业内部知识库",
        )
    if _is_external_web_search_query(message):
        return RuleDecision(
            route="tool",
            tool_hint="web_search",
            reason="问题涉及外部互联网或最新信息，应跳过知识库检索并优先使用 web_search 工具",
        )
    return None
