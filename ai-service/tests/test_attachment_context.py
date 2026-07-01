from types import SimpleNamespace
from unittest import TestCase

from app.agent.attachment_context import (
    build_attachment_contexts,
    build_multimodal_user_content,
    with_image_url,
    format_image_attachment_placeholders,
    format_text_attachment_contexts,
    image_attachment_contexts,
    text_like_attachment_contexts,
)


class AttachmentContextTest(TestCase):
    def test_build_attachment_contexts_normalizes_text_and_image_modalities(self):
        contexts = build_attachment_contexts([
            SimpleNamespace(
                fileName="guide.md",
                contentType="text/markdown",
                objectKey="agent-attachments/guide.md",
                contentText="操作指南",
                charCount=4,
            ),
            SimpleNamespace(
                fileName="screen.png",
                contentType="image/png",
                objectKey="agent-attachments/screen.png",
                contentText="",
            ),
        ])

        self.assertEqual("text", contexts[0].modality)
        self.assertEqual("image", contexts[1].modality)
        self.assertEqual([contexts[0]], text_like_attachment_contexts(contexts))
        self.assertEqual([contexts[1]], image_attachment_contexts(contexts))

    def test_formatters_keep_text_content_and_image_placeholder_separate(self):
        contexts = build_attachment_contexts([
            SimpleNamespace(
                fileName="guide.md",
                contentType="text/markdown",
                modality="text",
                objectKey="agent-attachments/guide.md",
                contentText="申请入口在服务中心。",
                charCount=10,
            ),
            SimpleNamespace(
                fileName="screen.png",
                contentType="image/png",
                modality="image",
                objectKey="agent-attachments/screen.png",
            ),
        ])

        text_block = format_text_attachment_contexts(text_like_attachment_contexts(contexts))
        image_block = format_image_attachment_placeholders(image_attachment_contexts(contexts))

        self.assertIn("申请入口在服务中心", text_block)
        self.assertIn("如果消息中包含对应 image_url", image_block)
        self.assertIn("agent-attachments/screen.png", image_block)
        self.assertNotIn("申请入口在服务中心", image_block)
    def test_build_multimodal_user_content_interleaves_image_labels_and_urls(self):
        contexts = build_attachment_contexts([
            SimpleNamespace(
                fileName="screen-1.png",
                contentType="image/png",
                modality="image",
                objectKey="agent-attachments/screen-1.png",
            ),
            SimpleNamespace(
                fileName="screen-2.jpg",
                contentType="image/jpeg",
                modality="image",
                objectKey="agent-attachments/screen-2.jpg",
            ),
        ])

        content = build_multimodal_user_content(
            "请对比图片",
            [
                with_image_url(contexts[0], "data:image/png;base64,Zmlyc3Q="),
                with_image_url(contexts[1], "data:image/jpeg;base64,c2Vjb25k"),
            ],
        )

        self.assertIsInstance(content, list)
        self.assertEqual({"type": "text", "text": "请对比图片"}, content[0])
        self.assertEqual("下面是图片 1：screen-1.png（image/png）。", content[1]["text"])
        self.assertEqual({"type": "image_url", "image_url": {"url": "data:image/png;base64,Zmlyc3Q="}}, content[2])
        self.assertEqual("下面是图片 2：screen-2.jpg（image/jpeg）。", content[3]["text"])
        self.assertEqual({"type": "image_url", "image_url": {"url": "data:image/jpeg;base64,c2Vjb25k"}}, content[4])
