from __future__ import annotations

import hmac
import hashlib
import re
import json
import os
import subprocess
import tempfile
import secrets
import time
from pathlib import Path
from typing import Any

import psycopg
from pydantic import BaseModel

import httpx
from cryptography.fernet import Fernet

from fastapi import Depends, FastAPI, File, Header, HTTPException, UploadFile, status
from fastapi.responses import JSONResponse

from .emuly_provider import EmulyClient

APP_NAME = "ShadowOS Cloud VM Control Plane"  # Authenticated KVM/libvirt management API
MAX_APK_BYTES = 512 * 1024 * 1024  # Enforced while streaming uploads
COMMAND_TIMEOUT_SECONDS = 20


def load_json_env(name: str, default: str) -> dict[str, Any]:
    try:
        value = json.loads(os.getenv(name, default))
    except json.JSONDecodeError as exc:
        raise RuntimeError(f"{name} must contain valid JSON") from exc
    if not isinstance(value, dict):
        raise RuntimeError(f"{name} must be a JSON object")
    return value


TOKENS = load_json_env("SHADOWOS_API_TOKENS", "{}")
INSTANCES = load_json_env("SHADOWOS_INSTANCES", "{}")
PROVIDER = os.getenv("SHADOWOS_PROVIDER", "libvirt").strip().lower()
EMULY_TOKEN_FILE = Path(os.getenv("EMULY_TOKEN_FILE", "/data/emuly.key"))
SUPABASE_URL = os.getenv("SUPABASE_URL", "").rstrip("/")
SUPABASE_ANON_KEY = os.getenv("SUPABASE_ANON_KEY", "").strip()
SUPABASE_STORAGE_KEY = os.getenv("SHADOWOS_EMULY_STORAGE_KEY", "").strip()
EMULY_ENCRYPTION_KEY = os.getenv("SHADOWOS_EMULY_ENCRYPTION_KEY", "").strip()
DATABASE_URL = os.getenv("DATABASE_URL", "").strip()



class DeviceEnrollmentRequest(BaseModel):
    pairing_code: str
    device_id: str
    device_name: str = "Android device"


def _device_db_ready() -> bool:
    if not DATABASE_URL:
        return False
    try:
        with psycopg.connect(DATABASE_URL, connect_timeout=8) as conn:
            conn.execute("CREATE TABLE IF NOT EXISTS shadowos_device_tokens (token_hash TEXT PRIMARY KEY, owner_id TEXT NOT NULL, device_id TEXT NOT NULL, device_name TEXT NOT NULL, created_at TIMESTAMPTZ NOT NULL DEFAULT now(), revoked_at TIMESTAMPTZ, UNIQUE(owner_id, device_id))")
            conn.execute("CREATE TABLE IF NOT EXISTS shadowos_device_pairing_codes (code_hash TEXT PRIMARY KEY, owner_id TEXT NOT NULL, expires_at TIMESTAMPTZ NOT NULL, used_at TIMESTAMPTZ)")
        return True
    except Exception:
        return False


def _device_token_owner(token: str) -> str | None:
    if not DATABASE_URL:
        return None
    digest = hashlib.sha256(token.encode()).hexdigest()
    try:
        with psycopg.connect(DATABASE_URL, connect_timeout=8) as conn:
            row = conn.execute("SELECT owner_id FROM shadowos_device_tokens WHERE token_hash=%s AND revoked_at IS NULL", (digest,)).fetchone()
        return row[0] if row else None
    except Exception:
        return None


def _supabase_rpc(function_name: str, payload: dict[str, str]) -> Any:
    if not SUPABASE_URL.startswith("https://") or not SUPABASE_ANON_KEY:
        raise RuntimeError("Supabase URL and publishable API key are not configured")
    response = httpx.post(
        f"{SUPABASE_URL}/rest/v1/rpc/{function_name}",
        headers={"apikey": SUPABASE_ANON_KEY, "Authorization": f"Bearer {SUPABASE_ANON_KEY}", "Content-Type": "application/json"},
        json=payload, timeout=12.0,
    )
    response.raise_for_status()
    return response.json()


def _read_encrypted_emuly_key() -> str | None:
    if not SUPABASE_STORAGE_KEY:
        raise RuntimeError("SHADOWOS_EMULY_STORAGE_KEY is not configured")
    value = _supabase_rpc("shadowos_read_secret", {"p_storage_key": SUPABASE_STORAGE_KEY, "p_secret_name": "emuly_agent_key"})
    return value if isinstance(value, str) and value else None


def durable_token_storage_ready() -> bool:
    if not (SUPABASE_URL.startswith("https://") and SUPABASE_ANON_KEY and SUPABASE_STORAGE_KEY and EMULY_ENCRYPTION_KEY):
        return False
    try:
        _read_encrypted_emuly_key()
        return True
    except Exception:
        return False


def read_emuly_key() -> str:
    if SUPABASE_URL:
        if not EMULY_ENCRYPTION_KEY:
            return ""
        try:
            encrypted = _read_encrypted_emuly_key()
            return Fernet(EMULY_ENCRYPTION_KEY.encode()).decrypt(encrypted.encode()).decode() if encrypted else ""
        except Exception:
            return ""
    try:
        return EMULY_TOKEN_FILE.read_text(encoding="utf-8").strip()
    except OSError:
        return os.getenv("EMULY_API_KEY", "").strip()


EMULY_CLIENT = EmulyClient(api_key=read_emuly_key()) if PROVIDER == "emuly" else None
EMULY_AUTH_SESSIONS: dict[str, dict[str, Any]] = {}


def persist_emuly_key(key: str) -> None:
    if SUPABASE_URL:
        if not EMULY_ENCRYPTION_KEY:
            raise RuntimeError("SHADOWOS_EMULY_ENCRYPTION_KEY is required for encrypted token storage")
        encrypted = Fernet(EMULY_ENCRYPTION_KEY.encode()).encrypt(key.encode()).decode()
        _supabase_rpc("shadowos_store_secret", {
            "p_storage_key": SUPABASE_STORAGE_KEY,
            "p_secret_name": "emuly_agent_key",
            "p_encrypted_value": encrypted,
        })
        if read_emuly_key() != key:
            raise RuntimeError("Stored Emuly credential did not verify")
        return
    EMULY_TOKEN_FILE.parent.mkdir(parents=True, exist_ok=True)
    temporary = EMULY_TOKEN_FILE.with_suffix(".tmp")
    temporary.write_text(key, encoding="utf-8")
    os.chmod(temporary, 0o600)
    temporary.replace(EMULY_TOKEN_FILE)
    os.chmod(EMULY_TOKEN_FILE, 0o600)
if PROVIDER not in {"libvirt", "emuly"}:
    raise RuntimeError("SHADOWOS_PROVIDER must be 'libvirt' or 'emuly'")


def run_command(args: list[str], timeout: int = COMMAND_TIMEOUT_SECONDS) -> str:
    try:
        result = subprocess.run(
            args, check=False, capture_output=True, text=True, timeout=timeout
        )
    except FileNotFoundError as exc:
        raise HTTPException(
            status_code=status.HTTP_503_SERVICE_UNAVAILABLE,
            detail=f"Required host utility is missing: {args[0]}",
        ) from exc
    except subprocess.TimeoutExpired as exc:
        raise HTTPException(
            status_code=status.HTTP_504_GATEWAY_TIMEOUT,
            detail=f"Host command timed out: {args[0]}",
        ) from exc
    if result.returncode != 0:
        detail = (result.stderr or result.stdout or "Host command failed").strip()
        raise HTTPException(
            status_code=status.HTTP_502_BAD_GATEWAY,
            detail=f"{args[0]} failed: {detail[:500]}",
        )
    return result.stdout.strip()


def current_user(authorization: str | None = Header(default=None)) -> str:
    if not authorization or not authorization.startswith("Bearer "):
        raise HTTPException(status_code=401, detail="Bearer token required")
    supplied = authorization[7:]
    for user_id, token in TOKENS.items():
        if isinstance(token, str) and hmac.compare_digest(supplied, token):
            return user_id
    enrolled_owner = _device_token_owner(supplied)
    if enrolled_owner:
        return enrolled_owner
    raise HTTPException(status_code=401, detail="Invalid bearer token")


def owned_instance(instance_id: str, user_id: str) -> dict[str, Any]:
    instance = INSTANCES.get(instance_id)
    if not isinstance(instance, dict) or instance.get("owner") != user_id:
        # Do not disclose whether another user's instance exists.
        raise HTTPException(status_code=404, detail="Instance not found")
    resource = instance.get("phone_id") if PROVIDER == "emuly" else instance.get("domain")
    if not isinstance(resource, str) or not resource or any(c.isspace() for c in resource):
        label = "Emuly phone_id" if PROVIDER == "emuly" else "libvirt domain"
        raise HTTPException(status_code=503, detail=f"Instance {label} is not configured")
    return instance


def single_owned_instance(user_id: str) -> tuple[str, dict[str, Any]]:
    matches = [
        (instance_id, config)
        for instance_id, config in INSTANCES.items()
        if isinstance(config, dict) and config.get("owner") == user_id
    ]
    if not matches:
        raise HTTPException(status_code=404, detail="No cloud VM is assigned to this account")
    if len(matches) != 1:
        raise HTTPException(status_code=409, detail="More than one VM is assigned; use the instance-specific API")
    instance_id, config = matches[0]
    owned_instance(instance_id, user_id)
    return instance_id, config


def guest_booted(adb_serial: str | None) -> bool:
    if not adb_serial:
        return False
    try:
        state = run_command(["adb", "-s", adb_serial, "get-state"], timeout=8)
        if state != "device":
            return False
        completed = run_command(
            ["adb", "-s", adb_serial, "shell", "getprop", "sys.boot_completed"],
            timeout=8,
        )
        return completed.strip() == "1"
    except HTTPException:
        return False


app = FastAPI(title=APP_NAME, version="0.1.0")


@app.get("/")
def root() -> dict[str, str]:
    return {"service": "ShadowOS Cloud Backend", "health": "/healthz", "readiness": "/readyz"}


@app.get("/healthz")
def healthz() -> dict[str, str]:
    return {"status": "ok", "service": "shadowos-cloud-backend"}


@app.post("/api/v1/devices/pairing-code")
def create_device_pairing_code(user_id: str = Depends(current_user)) -> dict[str, Any]:
    if not _device_db_ready():
        raise HTTPException(status_code=503, detail="Persistent device-token database is not configured or reachable")
    code = secrets.token_urlsafe(9)
    code_hash = hashlib.sha256(code.encode()).hexdigest()
    try:
        with psycopg.connect(DATABASE_URL, connect_timeout=8) as conn:
            conn.execute(
                "INSERT INTO shadowos_device_pairing_codes (code_hash, owner_id, expires_at) VALUES (%s, %s, now() + interval '10 minutes')",
                (code_hash, user_id),
            )
    except Exception as exc:
        raise HTTPException(status_code=503, detail=f"Pairing-code storage failed: {type(exc).__name__}") from exc
    return {"pairing_code": code, "expires_in": 600, "single_use": True}


@app.post("/api/v1/devices/enroll")
def enroll_device(request: DeviceEnrollmentRequest) -> dict[str, Any]:
    code = request.pairing_code.strip()
    device_id = request.device_id.strip()
    if not re.fullmatch(r"[A-Za-z0-9._:-]{8,128}", device_id):
        raise HTTPException(status_code=422, detail="Invalid device ID")
    code_hash = hashlib.sha256(code.encode()).hexdigest()
    token = secrets.token_urlsafe(48)
    token_hash = hashlib.sha256(token.encode()).hexdigest()
    try:
        with psycopg.connect(DATABASE_URL, connect_timeout=8) as conn:
            conn.execute("CREATE TABLE IF NOT EXISTS shadowos_device_tokens (token_hash TEXT PRIMARY KEY, owner_id TEXT NOT NULL, device_id TEXT NOT NULL, device_name TEXT NOT NULL, created_at TIMESTAMPTZ NOT NULL DEFAULT now(), revoked_at TIMESTAMPTZ, UNIQUE(owner_id, device_id))")
            conn.execute("CREATE TABLE IF NOT EXISTS shadowos_device_pairing_codes (code_hash TEXT PRIMARY KEY, owner_id TEXT NOT NULL, expires_at TIMESTAMPTZ NOT NULL, used_at TIMESTAMPTZ)")
            pairing = conn.execute(
                "UPDATE shadowos_device_pairing_codes SET used_at=now() WHERE code_hash=%s AND used_at IS NULL AND expires_at>now() RETURNING owner_id",
                (code_hash,),
            ).fetchone()
            if not pairing:
                raise HTTPException(status_code=401, detail="Pairing code is invalid, expired, or already used")
            conn.execute("INSERT INTO shadowos_device_tokens (token_hash, owner_id, device_id, device_name) VALUES (%s, %s, %s, %s) ON CONFLICT(owner_id, device_id) DO UPDATE SET token_hash=EXCLUDED.token_hash, device_name=EXCLUDED.device_name, created_at=now(), revoked_at=NULL", (token_hash, pairing[0], device_id, request.device_name[:80]))
    except HTTPException:
        raise
    except Exception as exc:
        raise HTTPException(status_code=503, detail=f"Device enrollment storage failed: {type(exc).__name__}") from exc
    return {"state": "enrolled", "access_token": token, "token_type": "bearer", "device_id": device_id}


@app.get("/readyz")
def readyz() -> dict[str, Any]:
    configured = bool(TOKENS) and bool(INSTANCES)
    libvirt_socket = Path("/var/run/libvirt/libvirt-sock").exists()
    provider_ready = bool(EMULY_CLIENT and EMULY_CLIENT.api_key) if PROVIDER == "emuly" else libvirt_socket
    return {
        "status": "ready" if configured and provider_ready else "not_configured",
        "provider": PROVIDER,
        "tokens_configured": bool(TOKENS),
        "instances_configured": bool(INSTANCES),
        "libvirt_socket_present": libvirt_socket,
        "provider_credentials_configured": bool(EMULY_CLIENT and EMULY_CLIENT.api_key) if PROVIDER == "emuly" else libvirt_socket,
        "token_storage": "supabase_encrypted" if SUPABASE_URL and EMULY_ENCRYPTION_KEY else "ephemeral_file",
        "durable_token_storage_configured": bool(SUPABASE_URL and SUPABASE_ANON_KEY and SUPABASE_STORAGE_KEY and EMULY_ENCRYPTION_KEY),
        "durable_token_storage_ready": durable_token_storage_ready(),
        "note": "A ready API is not proof that an Android guest is booted.",
    }


@app.post("/api/v1/emuly/auth/start")
def start_emuly_auth(user_id: str = Depends(current_user)) -> dict[str, Any]:
    if PROVIDER != "emuly" or EMULY_CLIENT is None:
        raise HTTPException(status_code=409, detail="ShadowOS is not configured for Emuly")
    if EMULY_CLIENT.api_key:
        return {"state": "authorized", "token_storage": "supabase_encrypted" if SUPABASE_URL and EMULY_ENCRYPTION_KEY else "ephemeral_file"}
    # Never complete an agent login into Render's ephemeral filesystem.
    if not durable_token_storage_ready():
        raise HTTPException(status_code=503, detail="Encrypted durable Postgres storage is not configured or reachable")
    result = EMULY_CLIENT.start_device_signin()
    device_code = result.get("device_code")
    verification_url = result.get("verification_uri_complete") or result.get("verification_uri")
    if not isinstance(device_code, str) or not isinstance(verification_url, str):
        raise HTTPException(status_code=502, detail="Emuly returned incomplete device sign-in details")
    session_id = secrets.token_urlsafe(24)
    interval = max(5, int(result.get("interval", 5)))
    expires_in = min(600, max(60, int(result.get("expires_in", 600))))
    EMULY_AUTH_SESSIONS[session_id] = {"owner": user_id, "device_code": device_code,
        "interval": interval, "expires_at": time.monotonic() + expires_in, "last_poll": 0.0}
    return {"state": "approval_required", "session_id": session_id, "verification_url": verification_url,
            "user_code": result.get("user_code"), "interval": interval, "expires_in": expires_in}


@app.get("/api/v1/emuly/auth/status")
def emuly_auth_status(user_id: str = Depends(current_user)) -> dict[str, Any]:
    if PROVIDER != "emuly" or EMULY_CLIENT is None:
        raise HTTPException(status_code=409, detail="ShadowOS is not configured for Emuly")
    return {
        "state": "authorized" if EMULY_CLIENT.api_key else "not_authorized",
        "token_storage": "supabase_encrypted" if SUPABASE_URL and EMULY_ENCRYPTION_KEY else "ephemeral_file",
        "durable_token_storage_configured": bool(SUPABASE_URL and SUPABASE_ANON_KEY and SUPABASE_STORAGE_KEY and EMULY_ENCRYPTION_KEY),
        "durable_token_storage_ready": durable_token_storage_ready(),
    }


@app.post("/api/v1/emuly/auth/{session_id}/poll")
def poll_emuly_auth(session_id: str, user_id: str = Depends(current_user)) -> dict[str, Any]:
    if PROVIDER != "emuly" or EMULY_CLIENT is None:
        raise HTTPException(status_code=409, detail="ShadowOS is not configured for Emuly")
    if EMULY_CLIENT.api_key:
        return {"state": "authorized"}
    session = EMULY_AUTH_SESSIONS.get(session_id)
    if not session or session.get("owner") != user_id:
        raise HTTPException(status_code=404, detail="Sign-in session not found")
    now = time.monotonic()
    if now >= session["expires_at"]:
        EMULY_AUTH_SESSIONS.pop(session_id, None)
        raise HTTPException(status_code=410, detail="Emuly sign-in expired; start a new sign-in")
    if now - session["last_poll"] < session["interval"]:
        return {"state": "pending", "retry_after": max(1, int(session["interval"] - (now - session["last_poll"])))}
    session["last_poll"] = now
    result = EMULY_CLIENT.poll_device_signin(session["device_code"])
    error = result.get("error")
    if error in {"authorization_pending", "slow_down"}:
        if error == "slow_down":
            session["interval"] += 5
        return {"state": "pending", "retry_after": session["interval"]}
    if error in {"access_denied", "expired_token"}:
        EMULY_AUTH_SESSIONS.pop(session_id, None)
        raise HTTPException(status_code=410, detail=f"Emuly sign-in {error}")
    key = result.get("key")
    if result.get("authorized") is not True or not isinstance(key, str):
        raise HTTPException(status_code=502, detail="Emuly sign-in returned an unexpected response")
    try:
        persist_emuly_key(key)
        # Read-after-write verification ensures the key survives process restarts.
        if read_emuly_key() != key:
            raise RuntimeError("Stored Emuly credential did not verify")
    except Exception as exc:
        raise HTTPException(status_code=503, detail=f"Emuly approved the device but durable token storage failed: {type(exc).__name__}") from exc
    EMULY_CLIENT.api_key = key
    EMULY_AUTH_SESSIONS.clear()
    return {"state": "authorized", "expires_at": result.get("expires_at"), "token_storage": "supabase_encrypted"}


@app.get("/api/v1/vm/status")
def vm_status(user_id: str = Depends(current_user)) -> dict[str, Any]:
    instance_id, config = single_owned_instance(user_id)
    return {"id": instance_id, **instance_status(instance_id, config)}


@app.post("/api/v1/vm/start")
def vm_start(user_id: str = Depends(current_user)) -> dict[str, Any]:
    instance_id, config = single_owned_instance(user_id)
    if PROVIDER == "emuly":
        assert EMULY_CLIENT is not None
        if not EMULY_CLIENT.api_key:
            authorization = start_emuly_auth(user_id)
            if authorization.get("state") == "approval_required":
                return {"id": instance_id, "state": "AUTH_REQUIRED", **authorization}
        result = EMULY_CLIENT.start_phone(config["phone_id"])
        return {"id": instance_id, "state": "BOOTING", "provider": "emuly", "provider_result": result}
    run_command(["virsh", "start", config["domain"]])
    return {"id": instance_id, "state": "BOOTING", "message": "VM start requested"}


@app.post("/api/v1/vm/stop")
def vm_stop(user_id: str = Depends(current_user)) -> dict[str, Any]:
    instance_id, config = single_owned_instance(user_id)
    if PROVIDER == "emuly":
        assert EMULY_CLIENT is not None
        result = EMULY_CLIENT.stop_phone(config["phone_id"])
        return {"id": instance_id, "state": "STOPPING", "storage": "persistent", "provider": "emuly", "provider_result": result}
    run_command(["virsh", "shutdown", config["domain"]])
    return {"id": instance_id, "state": "STOPPING", "storage": "persistent",
            "message": "Graceful guest shutdown requested; persistent disk is retained"}


@app.get("/api/v1/instances")
def list_instances(user_id: str = Depends(current_user)) -> dict[str, Any]:
    result = []
    for instance_id, config in INSTANCES.items():
        if isinstance(config, dict) and config.get("owner") == user_id:
            result.append({"id": instance_id, **instance_status(instance_id, config)})
    return {"instances": result}


def instance_status(instance_id: str, config: dict[str, Any]) -> dict[str, Any]:
    if PROVIDER == "emuly":
        assert EMULY_CLIENT is not None
        if not EMULY_CLIENT.api_key:
            return {
                "state": "AUTH_REQUIRED",
                "hypervisor_state": "authorization_required",
                "android_boot_completed": False,
                "browser_url": None,
                "capabilities": {"apk_install": False, "display_stream": False, "camera": False, "microphone": False},
            }
        phone = EMULY_CLIENT.get_phone(config["phone_id"])
        running = phone.get("state") == "running"
        android_ready = phone.get("android_state") == "ready" or phone.get("android") == "ready"
        return {
            "state": "ONLINE" if running and android_ready else ("BOOTING" if running else "STOPPED"),
            "hypervisor_state": phone.get("state", "unknown"),
            "android_boot_completed": bool(running and android_ready),
            "browser_url": phone.get("browser_url"),
            "capabilities": {
                "apk_install": bool(running and android_ready),
                "display_stream": False,
                "camera": False,
                "microphone": False,
            },
        }
    domain = config["domain"]
    state = run_command(["virsh", "domstate", domain]).lower()
    running = state == "running"
    serial = config.get("adb_serial")
    booted = running and guest_booted(serial)
    return {
        "state": "ONLINE" if booted else ("BOOTING" if running else "STOPPED"),
        "hypervisor_state": state,
        "android_boot_completed": booted,
        "capabilities": {
            "apk_install": bool(booted and serial),
            "display_stream": False,
            "camera": False,
            "microphone": False,
        },
        "browser_url": None,
    }


@app.get("/api/v1/instances/{instance_id}")
def get_instance(
    instance_id: str, user_id: str = Depends(current_user)
) -> dict[str, Any]:
    config = owned_instance(instance_id, user_id)
    return {"id": instance_id, **instance_status(instance_id, config)}


@app.post("/api/v1/instances/{instance_id}/start")
def start_instance(
    instance_id: str, user_id: str = Depends(current_user)
) -> dict[str, Any]:
    config = owned_instance(instance_id, user_id)
    if PROVIDER == "emuly":
        assert EMULY_CLIENT is not None
        result = EMULY_CLIENT.start_phone(config["phone_id"])
        return {"id": instance_id, "state": "BOOTING", "provider": "emuly", "provider_result": result}
    run_command(["virsh", "start", config["domain"]])
    return {"id": instance_id, "state": "BOOTING", "message": "VM start requested"}


@app.post("/api/v1/instances/{instance_id}/stop")
def stop_instance(
    instance_id: str, user_id: str = Depends(current_user)
) -> dict[str, Any]:
    config = owned_instance(instance_id, user_id)
    if PROVIDER == "emuly":
        assert EMULY_CLIENT is not None
        result = EMULY_CLIENT.stop_phone(config["phone_id"])
        return {"id": instance_id, "state": "STOPPING", "storage": "persistent", "provider": "emuly", "provider_result": result}
    run_command(["virsh", "shutdown", config["domain"]])
    return {
        "id": instance_id,
        "state": "STOPPING",
        "storage": "persistent",
        "message": "Graceful guest shutdown requested; persistent disk is retained",
    }


@app.post("/api/v1/instances/{instance_id}/apps")
async def install_apk(
    instance_id: str,
    apk: UploadFile = File(...),
    user_id: str = Depends(current_user),
) -> dict[str, Any]:
    config = owned_instance(instance_id, user_id)
    serial = config.get("adb_serial")
    if PROVIDER == "emuly":
        assert EMULY_CLIENT is not None
        phone = EMULY_CLIENT.get_phone(config["phone_id"])
        ready = phone.get("state") == "running" and (phone.get("android_state") == "ready" or phone.get("android") == "ready")
        if not ready:
            raise HTTPException(status_code=409, detail="Emuly Android phone is not ONLINE")
    elif not serial or not guest_booted(serial):
        raise HTTPException(status_code=409, detail="Android guest is not ONLINE")
    if not apk.filename or not apk.filename.lower().endswith(".apk"):
        raise HTTPException(status_code=415, detail="Only .apk files are accepted")

    temp_path: str | None = None
    total = 0
    try:
        with tempfile.NamedTemporaryFile(prefix="shadowos-", suffix=".apk", delete=False) as tmp:
            temp_path = tmp.name
            while chunk := await apk.read(1024 * 1024):
                total += len(chunk)
                if total > MAX_APK_BYTES:
                    raise HTTPException(status_code=413, detail="APK exceeds 512 MiB limit")
                tmp.write(chunk)
        if total == 0:
            raise HTTPException(status_code=400, detail="APK file is empty")
        if PROVIDER == "emuly":
            assert EMULY_CLIENT is not None
            result = EMULY_CLIENT.install_apk(config["phone_id"], temp_path)
            return {"id": instance_id, **result}
        output = run_command(
            ["adb", "-s", serial, "install", "-r", temp_path],
            timeout=180,
        )
        if "Success" not in output:
            raise HTTPException(status_code=502, detail="Guest package installer did not confirm success")
        return {"id": instance_id, "installed": True, "output": output}
    finally:
        if temp_path:
            Path(temp_path).unlink(missing_ok=True)
        await apk.close()


@app.get("/api/v1/instances/{instance_id}/stream")
def stream_not_configured(
    instance_id: str, user_id: str = Depends(current_user)
) -> JSONResponse:
    owned_instance(instance_id, user_id)
    return JSONResponse(
        status_code=501,
        content={
            "state": "NOT_IMPLEMENTED",
            "detail": "Authenticated WebRTC/display transport is not configured.",
        },
    )
