"""为要点和忠实度裁判定位回答原文，不用模糊相似度替代引文校验。"""

import re


_PUNCTUATION = str.maketrans({
    **dict.fromkeys("“”‘’「」『』'\"", '"'),
    "：": ":", "（": "(", "）": ")", "；": ";", "，": ",",
})


def _normalize(text: str) -> tuple[str, list[tuple[int, int]]]:
    """统一引号、空白和 Markdown 加粗格式，返回匹配文本和原文中的字符区间。"""
    markers = set()
    starts, ends = {}, {}
    for match in re.finditer(r"\*\*(?=\S)(.+?)(?<=\S)\*\*", text):
        markers.update((match.start(), match.start() + 1, match.end() - 2, match.end() - 1))
        starts[match.start(1)] = match.start()
        ends[match.end(1) - 1] = match.end()

    chars, offsets = [], []
    for index, char in enumerate(text.translate(_PUNCTUATION)):
        if index in markers:
            continue
        if char.isspace():
            # 数字和英文单词之间的空格不能直接删除，例如 1 2 不等于 12。
            if chars and chars[-1].isascii() and chars[-1].isalnum():
                chars.append(" ")
                offsets.append((index, index + 1))
            continue
        if chars and chars[-1] == " " and not (char.isascii() and char.isalnum()):
            chars.pop()
            offsets.pop()
        chars.append(char)
        offsets.append((starts.get(index, index), ends.get(index, index + 1)))
    return "".join(chars), offsets


def match_answer_quote(answer: str, quote: str) -> str | None:
    """在回答中找回裁判引文对应的连续原文，数字、条件或正文不匹配时返回 None。"""
    quote = quote.strip()
    if not quote:
        return None
    # 原文已完全匹配时保留格式。数字边界单独检查，不能把 1.5 中的 1. 当作句尾。
    if quote in answer and not re.search(r"^\d|\d[.,，。]?$", quote):
        return quote
    text, offsets = _normalize(answer)
    target, _ = _normalize(quote)
    if not target:
        return None

    # 句末标点可以不同，但不能在数字中间、条件中间截断。
    ending = target[-1] in "。.,;"
    body = target[:-1] if ending else target
    if not body:
        return None
    pattern = re.escape(body)
    if body[0].isdigit():
        pattern = r"(?<!\d)(?<!\d[.,])" + pattern
    if body[-1].isdigit():
        pattern += r"(?!\d|[.,]\d)"
    if ending:
        pattern += r"(?:[。;,.]|$)"
    match = re.search(pattern, text)
    # 长句只允许两种句首抄写偏差，后面至少 8 个字符必须一致。不对正文做编辑距离匹配。
    if not match and len(body) >= 10:
        if body.startswith("对") and not body.startswith("对于"):
            pattern = "对于" + pattern[1:]
        elif body.startswith(("这这", "那那")):
            pattern = pattern[1:]
        else:
            return None
        match = re.search(r"(?:^|(?<=[，,。;:！？]))" + pattern, text)
    if not match:
        return None
    # 只保存原回答中的切片，不把规范化后的文字当成回答原话。
    return answer[offsets[match.start()][0]:offsets[match.end() - 1][1]]
