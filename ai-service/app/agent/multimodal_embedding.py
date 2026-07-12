import base64
import io
import logging
import time
from dataclasses import dataclass
from functools import lru_cache
from typing import Any

import numpy as np
from fastapi import HTTPException

from app.config import config
from app.schemas import MultimodalImageEmbeddingRequest

logger = logging.getLogger(__name__)


@dataclass(frozen=True)
class MultimodalModelHandle:
    """已加载的多模态 embedding 模型和实际推理设备。"""

    model: Any
    device: str
    backend: str


def embed_multimodal_text(text: str) -> list[float]:
    """将文本编码为图文对齐空间向量，用于后续文搜图。"""
    started_at = time.perf_counter()
    if not config.MULTIMODAL_EMBEDDING_ENABLED:
        raise HTTPException(status_code=503, detail="多模态 embedding 未启用")
    normalized_text = (text or "").strip()
    if not normalized_text:
        raise HTTPException(status_code=400, detail="文本不能为空")
    handle = _load_multimodal_model()
    loaded_at = time.perf_counter()
    vector = _encode_text(handle.model, normalized_text)
    encoded_at = time.perf_counter()
    normalized = _normalize_and_resize(vector)
    finished_at = time.perf_counter()
    logger.info(
        "多模态 text embedding 完成，device=%s，backend=%s，load_ms=%.1f，encode_ms=%.1f，normalize_ms=%.1f，total_ms=%.1f",
        handle.device,
        handle.backend,
        (loaded_at - started_at) * 1000,
        (encoded_at - loaded_at) * 1000,
        (finished_at - encoded_at) * 1000,
        (finished_at - started_at) * 1000,
    )
    return normalized


def embed_multimodal_image(request: MultimodalImageEmbeddingRequest) -> list[float]:
    """将图片编码为图文对齐空间向量，用于写入图片向量库。"""
    started_at = time.perf_counter()
    if not config.MULTIMODAL_EMBEDDING_ENABLED:
        raise HTTPException(status_code=503, detail="多模态 embedding 未启用")
    image = _decode_data_url_image(request.data_url)
    decoded_at = time.perf_counter()
    handle = _load_multimodal_model()
    loaded_at = time.perf_counter()
    vector = _encode_image(handle.model, image)
    encoded_at = time.perf_counter()
    normalized = _normalize_and_resize(vector)
    finished_at = time.perf_counter()
    logger.info(
        "多模态 image embedding 完成，fileName=%s，device=%s，backend=%s，decode_ms=%.1f，load_ms=%.1f，encode_ms=%.1f，normalize_ms=%.1f，total_ms=%.1f",
        request.file_name,
        handle.device,
        handle.backend,
        (decoded_at - started_at) * 1000,
        (loaded_at - decoded_at) * 1000,
        (encoded_at - loaded_at) * 1000,
        (finished_at - encoded_at) * 1000,
        (finished_at - started_at) * 1000,
    )
    return normalized


@lru_cache(maxsize=1)
def _load_multimodal_model() -> MultimodalModelHandle:
    """懒加载多模态 embedding 模型，避免 ai-service 启动时就强依赖本地模型存在。"""
    model_name_or_path = config.MULTIMODAL_EMBEDDING_MODEL_PATH or config.MULTIMODAL_EMBEDDING_MODEL
    device = _resolve_device()
    logger.info("开始加载多模态 embedding 模型，model=%s，device=%s", model_name_or_path, device)
    try:
        from transformers import AutoModel

        model = AutoModel.from_pretrained(
            model_name_or_path,
            trust_remote_code=True,
            local_files_only=bool(config.MULTIMODAL_EMBEDDING_MODEL_PATH),
        )
        if hasattr(model, "encode_text") and hasattr(model, "encode_image"):
            model = _move_model_to_device(model, device)
            logger.info("多模态 embedding 模型加载成功，backend=transformers，model=%s，device=%s", model_name_or_path, device)
            return MultimodalModelHandle(model=model, device=device, backend="transformers")
    except Exception as error:
        logger.info(
            "transformers 多模态模型加载未命中，转为 SentenceTransformer 尝试，model=%s，error=%s",
            model_name_or_path,
            error.__class__.__name__,
        )

    try:
        from sentence_transformers import SentenceTransformer

        try:
            model = SentenceTransformer(
                model_name_or_path,
                device=device,
                trust_remote_code=True,
                local_files_only=bool(config.MULTIMODAL_EMBEDDING_MODEL_PATH),
            )
        except TypeError:
            model = SentenceTransformer(
                model_name_or_path,
                device=device,
                trust_remote_code=True,
            )
        logger.info("多模态 embedding 模型加载成功，backend=sentence-transformers，model=%s，device=%s", model_name_or_path, device)
        return MultimodalModelHandle(model=model, device=device, backend="sentence-transformers")
    except Exception as error:
        logger.exception("多模态 embedding 模型加载失败，model=%s", model_name_or_path)
        raise HTTPException(status_code=503, detail=f"多模态 embedding 模型加载失败：{error}") from error


def _resolve_device() -> str:
    """根据配置和本机 PyTorch CUDA 状态决定多模态 embedding 推理设备。"""
    configured = (config.MULTIMODAL_EMBEDDING_DEVICE or "auto").strip().lower()
    if configured == "auto":
        try:
            import torch

            return "cuda" if torch.cuda.is_available() else "cpu"
        except Exception as error:
            logger.warning("检测 CUDA 状态失败，回退 CPU，异常类型=%s", error.__class__.__name__)
            return "cpu"
    if configured == "cuda":
        try:
            import torch

            if torch.cuda.is_available():
                return "cuda"
            logger.warning("配置 MULTIMODAL_EMBEDDING_DEVICE=cuda，但 torch.cuda.is_available()=false，回退 CPU")
            return "cpu"
        except Exception as error:
            logger.warning("配置 CUDA 但 PyTorch 检测失败，回退 CPU，异常类型=%s", error.__class__.__name__)
            return "cpu"
    return "cpu"


def _move_model_to_device(model: Any, device: str) -> Any:
    """把 transformers 模型移动到指定设备，并切换为 eval 模式。"""
    if hasattr(model, "to"):
        model = model.to(device)
    if hasattr(model, "eval"):
        model.eval()
    return model


def _encode_text(model: Any, text: str) -> Any:
    """调用模型文本编码入口，优先使用 CLIP 类模型的 encode_text。"""
    with _inference_context():
        if hasattr(model, "encode_text"):
            try:
                return model.encode_text([text], truncate_dim=config.MULTIMODAL_EMBEDDING_VECTOR_SIZE)
            except TypeError:
                return model.encode_text([text])
        if hasattr(model, "encode"):
            return model.encode([text], normalize_embeddings=True)
        raise HTTPException(status_code=503, detail="当前多模态模型不支持文本编码")


def _encode_image(model: Any, image: Any) -> Any:
    """调用模型图片编码入口，优先使用 CLIP 类模型的 encode_image。"""
    with _inference_context():
        if hasattr(model, "encode_image"):
            try:
                return model.encode_image([image], truncate_dim=config.MULTIMODAL_EMBEDDING_VECTOR_SIZE)
            except TypeError:
                return model.encode_image([image])
        if hasattr(model, "encode"):
            return model.encode([image], normalize_embeddings=True)
        raise HTTPException(status_code=503, detail="当前多模态模型不支持图片编码")


def _inference_context() -> Any:
    """创建 PyTorch 推理上下文；未安装 torch 时返回空上下文。"""
    try:
        import torch

        return torch.inference_mode()
    except Exception:
        from contextlib import nullcontext

        return nullcontext()


def _decode_data_url_image(data_url: str) -> Any:
    """从 data:image/...;base64,... 解码图片并转换为 RGB PIL Image。"""
    if not data_url or "," not in data_url:
        raise HTTPException(status_code=400, detail="图片 data_url 格式不正确")
    try:
        from PIL import Image

        _, encoded = data_url.split(",", 1)
        image_bytes = base64.b64decode(encoded)
        return Image.open(io.BytesIO(image_bytes)).convert("RGB")
    except Exception as error:
        raise HTTPException(status_code=400, detail="图片 data_url 解码失败") from error


def _normalize_and_resize(raw_vector: Any) -> list[float]:
    """将模型输出转换为固定维度的 L2 归一化 float 列表。"""
    if hasattr(raw_vector, "detach"):
        raw_vector = raw_vector.detach().cpu().numpy()
    vector = np.asarray(raw_vector, dtype=np.float32)
    if vector.ndim == 2:
        vector = vector[0]
    if vector.ndim != 1:
        raise HTTPException(status_code=500, detail="多模态 embedding 输出维度不正确")
    target_size = config.MULTIMODAL_EMBEDDING_VECTOR_SIZE
    if vector.size < target_size:
        raise HTTPException(
            status_code=500,
            detail=f"多模态 embedding 维度不足，期望 {target_size}，实际 {vector.size}",
        )
    if vector.size > target_size:
        vector = vector[:target_size]
    norm = float(np.linalg.norm(vector))
    if norm > 0:
        vector = vector / norm
    return vector.astype(float).tolist()
