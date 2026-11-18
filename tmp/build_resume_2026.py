from __future__ import annotations

import re
from pathlib import Path

from docx import Document
from docx.enum.style import WD_STYLE_TYPE
from docx.enum.table import WD_CELL_VERTICAL_ALIGNMENT, WD_TABLE_ALIGNMENT
from docx.enum.text import WD_ALIGN_PARAGRAPH, WD_TAB_ALIGNMENT
from docx.oxml import OxmlElement
from docx.oxml.ns import qn
from docx.shared import Inches, Pt, RGBColor
from reportlab.lib.colors import HexColor
from reportlab.lib.pagesizes import A4
from reportlab.pdfbase import pdfmetrics
from reportlab.pdfbase.ttfonts import TTFont
from reportlab.pdfgen import canvas


ROOT = Path(r"D:\WorkSpace\agent-project\second-agent")
OUT_DIR = ROOT / "output" / "resume"
DOCX_PATH = OUT_DIR / "lvpin-resume-backend-ai-2026.docx"
PDF_PATH = OUT_DIR / "lvpin-resume-backend-ai-2026.pdf"

FONT = "Microsoft YaHei"
FONT_BOLD = "Microsoft YaHei Bold"
PDF_FONT = "YaHei"
PDF_FONT_BOLD = "YaHeiBold"

NAVY = "172033"
BLUE = "2374AB"
INK = "1D2635"
MUTED = "697586"
LINE = "C9D5E1"
PALE = "EAF3F9"


PROJECT_BULLETS = [
    (
        "Agent 运行时与实时交互：",
        "构建后端异步运行、同会话并发控制与运行状态持久化；通过 SSE 代理 LangGraph 流式事件，实现答案增量输出和人工审核反馈。",
    ),
    (
        "可控工具执行：",
        "基于 LangGraph 编排意图路由、检索、工具调用与答案生成；利用 interrupt/resume 实现高风险操作的审批、拒绝和编辑后恢复执行。",
    ),
    (
        "RAG 与检索优化：",
        "实现分块、文档版本与状态管理，接入 Qdrant Dense/Sparse Vectors、Hybrid Retrieval、RRF 与 Cross-Encoder Reranker；构造 30 条评测集验证检索路由和召回效果。",
    ),
    (
        "多模态与模型实验：",
        "支持文档、图像、音频、视频附件的解析和视觉上下文回传；使用 PyTorch、Transformers、SentenceTransformers、PEFT 完成 Embedding/Reranker 的 Pairwise、Triplet 与 LoRA 微调实验。",
    ),
]

INTERNSHIP_BULLETS = [
    (
        "数据采集与处理：",
        "使用 Python、Scrapy、Requests 构建采集脚本，对接第三方 API 与公开数据库，完成非结构化、半结构化数据的采集、清洗与 ETL。",
    ),
    (
        "数据治理与存储：",
        "使用 Pandas、NumPy 处理缺失、重复和异常数据，累计处理 5000 万级记录，并完成 MongoDB 存储与质量监控。",
    ),
    (
        "交付与协作：",
        "编写接口和数据字典文档，使用 Matplotlib、Seaborn 输出可视化分析，持续优化采集稳定性与执行效率。",
    ),
]

SKILLS = [
    (
        "编程与工程基础",
        "熟练使用 Python，熟悉 Java；掌握常用数据结构与算法、面向对象编程、集合、异常处理、I/O 及并发编程基础；熟悉 Linux、Shell、Git、Docker 与 Docker Compose。",
    ),
    (
        "服务端与数据",
        "熟悉 Spring Boot、MyBatis、FastAPI，理解 RESTful API、参数校验、异常处理、异步任务和 SSE；熟悉 MySQL、Redis、SQL，掌握表设计、索引、事务、复杂查询与缓存基础。",
    ),
    (
        "LLM 与 Agent",
        "熟悉 LangChain、LangGraph 和 OpenAI-compatible LLM API，了解 Prompt Engineering、Tool Calling、Structured Output、Context Management、Memory、ReAct、Human-in-the-Loop 与 MCP。",
    ),
    (
        "RAG 与检索",
        "掌握 RAG 的索引、召回、重排序与生成流程；熟悉 Embedding、Chunking、Metadata Filtering、Qdrant、Dense/Sparse Vectors、Hybrid Retrieval、RRF、Reranker 及检索评测。",
    ),
    (
        "模型与多模态",
        "了解 Transformer、BERT、GPT、VLM、OCR、ASR 与视频关键帧等基础；熟悉 PyTorch、Hugging Face Transformers、SentenceTransformers 和 PEFT，了解 SFT、Pairwise/Triplet Learning、LoRA/QLoRA。",
    ),
]


def set_run_font(run, size: float, color: str = INK, bold: bool = False) -> None:
    run.font.name = FONT
    run.font.size = Pt(size)
    run.font.bold = bold
    run.font.color.rgb = RGBColor.from_string(color)
    rpr = run._element.get_or_add_rPr()
    rfonts = rpr.rFonts
    rfonts.set(qn("w:ascii"), "Aptos")
    rfonts.set(qn("w:hAnsi"), "Aptos")
    rfonts.set(qn("w:eastAsia"), FONT)


def set_cell_margins(cell, top: int = 0, start: int = 0, bottom: int = 0, end: int = 0) -> None:
    tc = cell._tc
    tc_pr = tc.get_or_add_tcPr()
    tc_mar = tc_pr.first_child_found_in("w:tcMar")
    if tc_mar is None:
        tc_mar = OxmlElement("w:tcMar")
        tc_pr.append(tc_mar)
    for side, value in (("top", top), ("start", start), ("bottom", bottom), ("end", end)):
        node = tc_mar.find(qn(f"w:{side}"))
        if node is None:
            node = OxmlElement(f"w:{side}")
            tc_mar.append(node)
        node.set(qn("w:w"), str(value))
        node.set(qn("w:type"), "dxa")


def set_table_geometry(table, widths_dxa: list[int]) -> None:
    table.alignment = WD_TABLE_ALIGNMENT.LEFT
    table.autofit = False
    tbl_pr = table._tbl.tblPr
    tbl_w = tbl_pr.first_child_found_in("w:tblW")
    tbl_w.set(qn("w:w"), str(sum(widths_dxa)))
    tbl_w.set(qn("w:type"), "dxa")
    layout = tbl_pr.first_child_found_in("w:tblLayout")
    if layout is None:
        layout = OxmlElement("w:tblLayout")
        tbl_pr.append(layout)
    layout.set(qn("w:type"), "fixed")
    tbl_ind = tbl_pr.first_child_found_in("w:tblInd")
    if tbl_ind is None:
        tbl_ind = OxmlElement("w:tblInd")
        tbl_pr.append(tbl_ind)
    tbl_ind.set(qn("w:w"), "0")
    tbl_ind.set(qn("w:type"), "dxa")
    for col, width in zip(table.columns, widths_dxa):
        for cell in col.cells:
            cell.width = Inches(width / 1440)
            tc_w = cell._tc.tcPr.tcW
            tc_w.set(qn("w:w"), str(width))
            tc_w.set(qn("w:type"), "dxa")


def set_cell_border(cell, **kwargs) -> None:
    tc = cell._tc
    tc_pr = tc.get_or_add_tcPr()
    tc_borders = tc_pr.first_child_found_in("w:tcBorders")
    if tc_borders is None:
        tc_borders = OxmlElement("w:tcBorders")
        tc_pr.append(tc_borders)
    for edge, data in kwargs.items():
        tag = qn(f"w:{edge}")
        element = tc_borders.find(tag)
        if element is None:
            element = OxmlElement(f"w:{edge}")
            tc_borders.append(element)
        for key, value in data.items():
            element.set(qn(f"w:{key}"), str(value))


def paragraph_border_bottom(paragraph, color: str = LINE, size: int = 8, space: int = 8) -> None:
    p = paragraph._p
    p_pr = p.get_or_add_pPr()
    p_bdr = p_pr.first_child_found_in("w:pBdr")
    if p_bdr is None:
        p_bdr = OxmlElement("w:pBdr")
        p_pr.append(p_bdr)
    bottom = OxmlElement("w:bottom")
    bottom.set(qn("w:val"), "single")
    bottom.set(qn("w:sz"), str(size))
    bottom.set(qn("w:space"), str(space))
    bottom.set(qn("w:color"), color)
    p_bdr.append(bottom)


def add_text(paragraph, text: str, size: float, color: str = INK, bold: bool = False):
    run = paragraph.add_run(text)
    set_run_font(run, size, color, bold)
    return run


def add_section_heading(doc: Document, chinese: str, english: str) -> None:
    p = doc.add_paragraph(style="Resume Section")
    p.paragraph_format.space_before = Pt(5)
    p.paragraph_format.space_after = Pt(3)
    r = p.add_run(chinese)
    set_run_font(r, 10.2, NAVY, True)
    r = p.add_run(f"  {english}")
    set_run_font(r, 7.3, BLUE, True)
    paragraph_border_bottom(p, BLUE, 10, 3)


def add_role_line(doc: Document, title: str, org: str, date: str) -> None:
    p = doc.add_paragraph()
    p.paragraph_format.space_before = Pt(0)
    p.paragraph_format.space_after = Pt(0.8)
    p.paragraph_format.line_spacing = 1.0
    p.paragraph_format.tab_stops.add_tab_stop(Inches(7.15), WD_TAB_ALIGNMENT.RIGHT)
    add_text(p, title, 9.8, INK, True)
    add_text(p, f"  |  {org}", 9.0, MUTED, False)
    add_text(p, f"\t{date}", 8.5, MUTED, False)


def add_tech_line(doc: Document, text: str) -> None:
    p = doc.add_paragraph()
    p.paragraph_format.space_before = Pt(0)
    p.paragraph_format.space_after = Pt(1.6)
    p.paragraph_format.line_spacing = 1.0
    add_text(p, text, 8.2, BLUE, False)


def add_bullet(doc: Document, label: str, body: str) -> None:
    p = doc.add_paragraph(style="List Bullet")
    p.paragraph_format.left_indent = Inches(0.16)
    p.paragraph_format.first_line_indent = Inches(-0.16)
    p.paragraph_format.space_before = Pt(0)
    p.paragraph_format.space_after = Pt(1.5)
    p.paragraph_format.line_spacing = 1.04
    add_text(p, label, 8.65, INK, True)
    add_text(p, body, 8.65, INK, False)


def add_skill(doc: Document, label: str, body: str) -> None:
    p = doc.add_paragraph()
    p.paragraph_format.space_before = Pt(0)
    p.paragraph_format.space_after = Pt(1.3)
    p.paragraph_format.line_spacing = 1.03
    add_text(p, f"{label}：", 8.55, NAVY, True)
    add_text(p, body, 8.55, INK, False)


def build_docx() -> None:
    doc = Document()
    section = doc.sections[0]
    section.page_width = Inches(8.27)
    section.page_height = Inches(11.69)
    section.top_margin = Inches(0.42)
    section.bottom_margin = Inches(0.43)
    section.left_margin = Inches(0.55)
    section.right_margin = Inches(0.55)
    section.header_distance = Inches(0.2)
    section.footer_distance = Inches(0.2)

    normal = doc.styles["Normal"]
    normal.font.name = FONT
    normal.font.size = Pt(8.7)
    normal._element.rPr.rFonts.set(qn("w:eastAsia"), FONT)
    normal.paragraph_format.space_after = Pt(0)
    normal.paragraph_format.line_spacing = 1.05

    resume_section = doc.styles.add_style("Resume Section", WD_STYLE_TYPE.PARAGRAPH)
    resume_section.base_style = normal
    resume_section.font.name = FONT
    resume_section._element.rPr.rFonts.set(qn("w:eastAsia"), FONT)
    resume_section.paragraph_format.space_after = Pt(3)
    resume_section.paragraph_format.keep_with_next = True

    list_style = doc.styles["List Bullet"]
    list_style.base_style = normal
    list_style.font.name = FONT
    list_style._element.rPr.rFonts.set(qn("w:eastAsia"), FONT)
    list_style.paragraph_format.left_indent = Inches(0.16)
    list_style.paragraph_format.first_line_indent = Inches(-0.16)
    list_style.paragraph_format.space_after = Pt(1.5)

    header = doc.add_table(rows=1, cols=2)
    set_table_geometry(header, [5150, 5150])
    header_left, header_right = header.rows[0].cells
    for cell in (header_left, header_right):
        cell.vertical_alignment = WD_CELL_VERTICAL_ALIGNMENT.CENTER
        set_cell_margins(cell, top=0, start=0, bottom=0, end=0)
        set_cell_border(cell, top={"val": "nil"}, bottom={"val": "nil"}, start={"val": "nil"}, end={"val": "nil"})

    p = header_left.paragraphs[0]
    p.paragraph_format.space_after = Pt(0)
    add_text(p, "吕品", 23, NAVY, True)
    p = header_left.add_paragraph()
    p.paragraph_format.space_before = Pt(0)
    p.paragraph_format.space_after = Pt(0)
    add_text(p, "求职方向：后端 AI 开发实习生", 9.2, BLUE, True)

    contact_lines = [
        "北京  |  24 岁",
        "17648217428  |  lvpin824@163.com",
        "硕士在读  |  北京科技大学",
    ]
    p = header_right.paragraphs[0]
    for index, text in enumerate(contact_lines):
        if index:
            p = header_right.add_paragraph()
        p.alignment = WD_ALIGN_PARAGRAPH.RIGHT
        p.paragraph_format.space_before = Pt(0)
        p.paragraph_format.space_after = Pt(0)
        add_text(p, text, 8.2, MUTED, False)

    rule = doc.add_paragraph()
    rule.paragraph_format.space_before = Pt(2.5)
    rule.paragraph_format.space_after = Pt(0)
    paragraph_border_bottom(rule, BLUE, 14, 0)

    add_section_heading(doc, "项目经历", "PROJECT EXPERIENCE")
    add_role_line(doc, "WorkPilot｜企业知识服务与业务协同 Agent 系统", "个人项目", "2026.05 - 至今")
    add_tech_line(doc, "Java / Spring Boot  ·  Python / FastAPI  ·  MySQL / Redis  ·  LangGraph / Qdrant / MinIO")
    for label, body in PROJECT_BULLETS:
        add_bullet(doc, label, body)

    add_section_heading(doc, "实习经历", "INTERNSHIP EXPERIENCE")
    add_role_line(doc, "数据采集实习生", "甲骨易（北京）语言科技股份有限公司", "2024.10 - 2025.02")
    for label, body in INTERNSHIP_BULLETS:
        add_bullet(doc, label, body)

    add_section_heading(doc, "教育背景", "EDUCATION")
    add_role_line(doc, "北京科技大学", "计算机技术 | 硕士（推免）", "2025.08 - 至今")
    add_role_line(doc, "内蒙古科技大学", "数据科学与大数据技术 | 本科", "2021.09 - 2025.07")

    add_section_heading(doc, "职业技能", "TECHNICAL SKILLS")
    for label, body in SKILLS:
        add_skill(doc, label, body)

    add_section_heading(doc, "荣誉证书", "HONORS & CERTIFICATIONS")
    p = doc.add_paragraph()
    p.paragraph_format.space_before = Pt(0)
    p.paragraph_format.space_after = Pt(0)
    p.paragraph_format.line_spacing = 1.02
    add_text(p, "国家奖学金、校级一等奖学金、校级/自治区级三好学生；ACM-ICPC 丝绸之路全国邀请赛金奖、ACM-ICPC 中国西部程序设计竞赛铜奖、蓝桥杯省一等奖；CET-6、华为 HCIA。", 8.45, INK, False)

    OUT_DIR.mkdir(parents=True, exist_ok=True)
    doc.save(DOCX_PATH)


def register_pdf_fonts() -> None:
    if PDF_FONT not in pdfmetrics.getRegisteredFontNames():
        pdfmetrics.registerFont(TTFont(PDF_FONT, r"C:\Windows\Fonts\msyh.ttc", subfontIndex=0))
        pdfmetrics.registerFont(TTFont(PDF_FONT_BOLD, r"C:\Windows\Fonts\msyhbd.ttc", subfontIndex=0))


def pdf_width(text: str, font: str, size: float) -> float:
    return pdfmetrics.stringWidth(text, font, size)


def split_tokens(text: str) -> list[str]:
    return re.findall(r"[A-Za-z0-9_./+:-]+|\s+|.", text)


def wrap_text(text: str, font: str, size: float, max_width: float) -> list[str]:
    lines: list[str] = []
    line = ""
    for token in split_tokens(text):
        candidate = line + token
        if line and pdf_width(candidate, font, size) > max_width:
            lines.append(line.rstrip())
            line = token.lstrip()
        else:
            line = candidate
    if line:
        lines.append(line.rstrip())
    return lines or [""]


def draw_line(c: canvas.Canvas, x1: float, y1: float, x2: float, y2: float, color: str, width: float) -> None:
    c.setStrokeColor(HexColor(f"#{color}"))
    c.setLineWidth(width)
    c.line(x1, y1, x2, y2)


def draw_text(c: canvas.Canvas, text: str, x: float, y: float, font: str, size: float, color: str = INK) -> None:
    c.setFillColor(HexColor(f"#{color}"))
    c.setFont(font, size)
    c.drawString(x, y, text)


def draw_right(c: canvas.Canvas, text: str, right: float, y: float, font: str, size: float, color: str = MUTED) -> None:
    draw_text(c, text, right - pdf_width(text, font, size), y, font, size, color)


def draw_section(c: canvas.Canvas, y: float, title: str, english: str, left: float, right: float) -> float:
    c.setFillColor(HexColor(f"#{BLUE}"))
    c.rect(left, y - 2.5, 3, 12, fill=1, stroke=0)
    draw_text(c, title, left + 8, y, PDF_FONT_BOLD, 10.3, NAVY)
    draw_text(c, english, left + 53, y + 0.5, PDF_FONT_BOLD, 6.9, BLUE)
    draw_line(c, left, y - 6.5, right, y - 6.5, LINE, 0.55)
    return y - 20


def draw_role(c: canvas.Canvas, y: float, title: str, org: str, date: str, left: float, right: float) -> float:
    draw_text(c, title, left, y, PDF_FONT_BOLD, 9.3, INK)
    title_width = pdf_width(title, PDF_FONT_BOLD, 9.3)
    draw_text(c, f"  |  {org}", left + title_width, y + 0.1, PDF_FONT, 8.55, MUTED)
    draw_right(c, date, right, y + 0.2, PDF_FONT, 8.25, MUTED)
    return y - 12


def draw_tech(c: canvas.Canvas, y: float, text: str, left: float) -> float:
    draw_text(c, text, left, y, PDF_FONT, 7.75, BLUE)
    return y - 11


def draw_bullet(c: canvas.Canvas, y: float, label: str, body: str, left: float, right: float) -> float:
    bullet_x = left + 1
    text_x = left + 10
    size = 8.15
    line_height = 11.25
    full_text = label + body
    lines = wrap_text(full_text, PDF_FONT, size, right - text_x)
    c.setFillColor(HexColor(f"#{BLUE}"))
    c.circle(bullet_x + 1.4, y + 2.8, 1.3, fill=1, stroke=0)
    for index, line in enumerate(lines):
        draw_text(c, line, text_x, y - index * line_height, PDF_FONT, size, INK)
    return y - len(lines) * line_height - 1.5


def draw_skill(c: canvas.Canvas, y: float, label: str, body: str, left: float, right: float) -> float:
    size = 8.05
    label_size = 8.05
    label_text = f"{label}："
    label_w = pdf_width(label_text, PDF_FONT_BOLD, label_size)
    first_width = right - left - label_w
    body_lines = wrap_text(body, PDF_FONT, size, first_width)
    draw_text(c, label_text, left, y, PDF_FONT_BOLD, label_size, NAVY)
    if body_lines:
        draw_text(c, body_lines[0], left + label_w, y, PDF_FONT, size, INK)
    line_height = 10.6
    remaining = "".join(body_lines[1:])
    for index, line in enumerate(wrap_text(remaining, PDF_FONT, size, right - left), start=1):
        draw_text(c, line, left, y - index * line_height, PDF_FONT, size, INK)
    total_lines = 1 + len(wrap_text(remaining, PDF_FONT, size, right - left)) if remaining else 1
    return y - total_lines * line_height - 0.7


def build_pdf() -> None:
    register_pdf_fonts()
    c = canvas.Canvas(str(PDF_PATH), pagesize=A4)
    page_w, page_h = A4
    left, right = 40, page_w - 40
    y = page_h - 44

    draw_text(c, "吕品", left, y, PDF_FONT_BOLD, 23, NAVY)
    draw_text(c, "求职方向：后端 AI 开发实习生", left, y - 17, PDF_FONT_BOLD, 8.8, BLUE)
    draw_right(c, "北京  |  24 岁", right, y + 5, PDF_FONT, 8.15, MUTED)
    draw_right(c, "17648217428  |  lvpin824@163.com", right, y - 8, PDF_FONT, 8.15, MUTED)
    draw_right(c, "硕士在读  |  北京科技大学", right, y - 21, PDF_FONT, 8.15, MUTED)
    draw_line(c, left, y - 32, right, y - 32, BLUE, 1.4)
    y -= 51

    y = draw_section(c, y, "项目经历", "PROJECT EXPERIENCE", left, right)
    y = draw_role(c, y, "WorkPilot｜企业知识服务与业务协同 Agent 系统", "个人项目", "2026.05 - 至今", left, right)
    y = draw_tech(c, y, "Java / Spring Boot  ·  Python / FastAPI  ·  MySQL / Redis  ·  LangGraph / Qdrant / MinIO", left)
    for label, body in PROJECT_BULLETS:
        y = draw_bullet(c, y, label, body, left, right)

    y -= 3
    y = draw_section(c, y, "实习经历", "INTERNSHIP EXPERIENCE", left, right)
    y = draw_role(c, y, "数据采集实习生", "甲骨易（北京）语言科技股份有限公司", "2024.10 - 2025.02", left, right)
    for label, body in INTERNSHIP_BULLETS:
        y = draw_bullet(c, y, label, body, left, right)

    y -= 3
    y = draw_section(c, y, "教育背景", "EDUCATION", left, right)
    y = draw_role(c, y, "北京科技大学", "计算机技术 | 硕士（推免）", "2025.08 - 至今", left, right)
    y = draw_role(c, y, "内蒙古科技大学", "数据科学与大数据技术 | 本科", "2021.09 - 2025.07", left, right)

    y -= 2
    y = draw_section(c, y, "职业技能", "TECHNICAL SKILLS", left, right)
    for label, body in SKILLS:
        y = draw_skill(c, y, label, body, left, right)

    y -= 2
    y = draw_section(c, y, "荣誉证书", "HONORS & CERTIFICATIONS", left, right)
    honors = "国家奖学金、校级一等奖学金、校级/自治区级三好学生；ACM-ICPC 丝绸之路全国邀请赛金奖、ACM-ICPC 中国西部程序设计竞赛铜奖、蓝桥杯省一等奖；CET-6、华为 HCIA。"
    for index, line in enumerate(wrap_text(honors, PDF_FONT, 8.05, right - left)):
        draw_text(c, line, left, y - index * 10.8, PDF_FONT, 8.05, INK)

    c.save()


if __name__ == "__main__":
    build_docx()
    build_pdf()
    print(DOCX_PATH)
    print(PDF_PATH)
