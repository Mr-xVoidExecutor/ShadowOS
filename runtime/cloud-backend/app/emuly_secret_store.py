"""Encrypted durable storage for the Emuly agent credential.

Production uses Supabase Postgres through its REST API. The agent key is
AES-256-GCM encrypted before it leaves this process; only ciphertext is stored.
"""
from __future__ import annotations

import base64
import hashlib
import os
import secrets
from typing import Any

import httpx
from fastapi import HTTPException

SECRET_NAME = "emuly_agent_key"


def _config() -> tuple[str, str, bytes]:
    url = os.getenv("SUPABASE_URL", "").rstrip("/")
    service_key = os.getenv("SUPABASE_SERVICE_ROLE_KEY", "")
    encryption_secret = os.getenv("SHADOWOS_EMULY_ENCRYPTION_KEY", "")
    if not url.startswith("https://") or not service_key or not encryption_secret:
        raise HTTPException(
            status_code=503,
            detail="Durable Emuly storage is not configured. Connect the ShadowOS Supabase database first.",
        )
    # Hash a high-entropy Render-generated secret into a fixed 256-bit AES key.
    key = hashlib.sha256(encryption_secret.encode("utf-8")).digest()
    return url, service_key, key


def _headers(service_key: str) -> dict[str, str]:
    return {
        "apikey": service_key,
        "Authorization": f"Bearer {service_key}",
        "Content-Type": "application/json",
        "Accept": "application/json",
    }


def _encrypt(value: str, key: bytes) -> str:
    from cryptography.hazmat.primitives.ciphers.aead import AESGCM
    nonce = secrets.token_bytes(12)
    ciphertext = AESGCM(key).encrypt(nonce, value.encode("utf-8"), SECRET_NAME.encode("utf-8"))
    return "v1:" + base64.urlsafe_b64encode(nonce + ciphertext).decode("ascii")


def _decrypt(value: str, key: bytes) -> str:
    from cryptography.hazmat.primitives.ciphers.aead import AESGCM
    if not value.startswith("v1:"):
        raise ValueError("Unknown encrypted Emuly credential format")
    raw = base64.urlsafe_b64decode(value[3:].encode("ascii"))
    if len(raw) < 29:
        raise ValueError("Encrypted Emuly credential is truncated")
    return AESGCM(key).decrypt(raw[:12], raw[12:], SECRET_NAME.encode("utf-8")).decode("utf-8")


def load_emuly_key() -> str:
    url, service_key, key = _config()
    endpoint = f"{url}/rest/v1/shadowos_secrets?secret_name=eq.{SECRET_NAME}&select=encrypted_value&limit=1"
    try:
        response = httpx.get(endpoint, headers=_headers(service_key), timeout=15.0)
        response.raise_for_status()
        rows: list[dict[str, Any]] = response.json()
        if not rows:
            return ""
        return _decrypt(str(rows[0]["encrypted_value"]), key)
    except httpx.HTTPError as exc:
        raise RuntimeError(f"Could not read durable Emuly credential storage: {type(exc).__name__}") from exc


def save_emuly_key(value: str) -> None:
    if not value.startswith("emk_"):
        raise ValueError("Emuly returned an invalid agent key")
    url, service_key, key = _config()
    endpoint = f"{url}/rest/v1/shadowos_secrets?on_conflict=secret_name"
    payload = {"secret_name": SECRET_NAME, "encrypted_value": _encrypt(value, key)}
    try:
        response = httpx.post(
            endpoint,
            headers={**_headers(service_key), "Prefer": "resolution=merge-duplicates,return=minimal"},
            json=payload,
            timeout=15.0,
        )
        response.raise_for_status()
        # Read-after-write verification: don't tell the app authorization succeeded
        # until the encrypted value can be fetched and decrypted.
        if load_emuly_key() != value:
            raise RuntimeError("Durable Emuly credential verification failed")
    except httpx.HTTPError as exc:
        raise RuntimeError(f"Could not save durable Emuly credential: {type(exc).__name__}") from exc

def storage_configured() -> bool:
    return bool(
        os.getenv("SUPABASE_URL", "").startswith("https://")
        and os.getenv("SUPABASE_SERVICE_ROLE_KEY")
        and os.getenv("SHADOWOS_EMULY_ENCRYPTION_KEY")
    )
