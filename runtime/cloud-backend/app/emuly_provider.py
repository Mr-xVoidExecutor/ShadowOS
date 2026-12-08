"""Emuly Codespaces Android provider for ShadowOS."""
from __future__ import annotations

import hashlib
import os
import time
import uuid
from pathlib import Path
from typing import Any
from urllib.parse import quote

import httpx
from fastapi import HTTPException


class EmulyClient:
    """Small, authenticated client for Emuly's documented /v1 API."""

    def __init__(self, base_url: str | None = None, api_key: str | None = None):
        self.base_url = (base_url or os.getenv("EMULY_BASE_URL", "https://emuly.xyz")).rstrip("/")
        self.api_key = api_key or os.getenv("EMULY_API_KEY", "")
        if not self.base_url.startswith("https://") and "localhost" not in self.base_url and "127.0.0.1" not in self.base_url:
            raise RuntimeError("EMULY_BASE_URL must use HTTPS")
        if not self.api_key:
            raise RuntimeError("EMULY_API_KEY is required when SHADOWOS_PROVIDER=emuly")

    def _request(self, method: str, path: str, *, json: Any = None, content: bytes | None = None,
                 headers: dict[str, str] | None = None, timeout: float = 45.0) -> httpx.Response:
        request_headers = {"Authorization": f"Bearer {self.api_key}", "Accept": "application/json"}
        request_headers.update(headers or {})
        try:
            response = httpx.request(
                method, self.base_url + path, json=json, content=content,
                headers=request_headers, timeout=timeout,
            )
        except httpx.HTTPError as exc:
            raise HTTPException(status_code=502, detail=f"Emuly connection failed: {type(exc).__name__}") from exc
        if response.status_code >= 400:
            try:
                body = response.json()
                detail = body.get("message") or body.get("error") or body.get("detail") or "Emuly request failed"
            except ValueError:
                detail = "Emuly request failed"
            raise HTTPException(status_code=response.status_code if response.status_code in (400, 401, 403, 404, 409, 413, 429) else 502,
                                detail=f"Emuly: {str(detail)[:350]}")
        return response

    @staticmethod
    def _phone_path(phone_id: str) -> str:
        if not phone_id or len(phone_id) > 100:
            raise HTTPException(status_code=400, detail="Invalid Emuly phone ID")
        return "/v1/phones/" + quote(phone_id, safe="")

    def get_phone(self, phone_id: str) -> dict[str, Any]:
        return self._request("GET", self._phone_path(phone_id)).json()

    def start_phone(self, phone_id: str) -> dict[str, Any]:
        response = self._request("POST", self._phone_path(phone_id) + "/start", json={})
        return response.json()

    def stop_phone(self, phone_id: str) -> dict[str, Any]:
        response = self._request("POST", self._phone_path(phone_id) + "/stop", json={})
        return response.json()

    def install_apk(self, phone_id: str, apk_path: str) -> dict[str, Any]:
        path = Path(apk_path)
        total = path.stat().st_size
        if total <= 0:
            raise HTTPException(status_code=400, detail="APK file is empty")
        digest = hashlib.sha256()
        with path.open("rb") as source:
            for block in iter(lambda: source.read(1024 * 1024), b""):
                digest.update(block)
        base = self._phone_path(phone_id) + "/app-installs"
        operation = self._request(
            "POST", base, json={
                "source": "upload", "key": str(uuid.uuid4()),
                "filename": path.name, "totalBytes": total, "sha256": digest.hexdigest(),
            },
        ).json()
        operation_id = operation.get("id") or operation.get("operationId")
        if not operation_id:
            raise HTTPException(status_code=502, detail="Emuly did not return an APK install operation ID")
        if not operation.get("cached"):
            with path.open("rb") as source:
                offset = 0
                while chunk := source.read(4 * 1024 * 1024):
                    chunk_sha = hashlib.sha256(chunk).hexdigest()
                    self._request(
                        "PUT", f"{base}/{quote(str(operation_id), safe='')}/content",
                        content=chunk,
                        headers={
                            "Content-Type": "application/octet-stream",
                            "X-Upload-Offset": str(offset),
                            "X-Chunk-Sha256": chunk_sha,
                        },
                    )
                    offset += len(chunk)
        self._request("POST", f"{base}/{quote(str(operation_id), safe='')}/complete", json={})
        deadline = time.monotonic() + 180
        while time.monotonic() < deadline:
            result = self._request("GET", f"{base}/{quote(str(operation_id), safe='')}").json()
            stage = result.get("stage")
            if stage == "succeeded":
                return {"installed": True, "operation_id": operation_id, "stage": stage}
            if stage in {"failed", "cancelled", "interrupted"}:
                raise HTTPException(status_code=502, detail=f"Emuly APK installation {stage}: {str(result.get('message', ''))[:250]}")
            time.sleep(2)
        raise HTTPException(status_code=504, detail="Timed out waiting for Emuly to finish installing the APK")
