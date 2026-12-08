from fastapi.testclient import TestClient
from cryptography.fernet import Fernet

from app import main

client = TestClient(main.app)


def auth(token: str = "test-secret") -> dict[str, str]:
    return {"Authorization": f"Bearer {token}"}


def setup_function() -> None:
    main.EMULY_AUTH_SESSIONS.clear()
    main.TOKENS.clear()
    main.TOKENS.update({"alice": "test-secret", "bob": "other-secret"})
    main.INSTANCES.clear()
    main.INSTANCES.update(
        {
            "alice-vm": {"owner": "alice", "domain": "alice-domain", "adb_serial": "127.0.0.1:5555"},
            "bob-vm": {"owner": "bob", "domain": "bob-domain", "adb_serial": "127.0.0.1:5556"},
        }
    )


def test_health_is_public() -> None:
    assert client.get("/healthz").json()["status"] == "ok"


def test_authentication_is_required() -> None:
    assert client.get("/api/v1/instances").status_code == 401


def test_user_only_sees_owned_instances(monkeypatch) -> None:
    monkeypatch.setattr(main, "instance_status", lambda instance_id, config: {"state": "STOPPED"})
    response = client.get("/api/v1/instances", headers=auth())
    assert response.status_code == 200
    assert [item["id"] for item in response.json()["instances"]] == ["alice-vm"]


def test_cross_user_instance_is_hidden() -> None:
    response = client.get("/api/v1/instances/bob-vm", headers=auth())
    assert response.status_code == 404


def test_start_uses_virsh_domain(monkeypatch) -> None:
    calls = []
    monkeypatch.setattr(main, "run_command", lambda args, timeout=20: calls.append(args) or "")
    response = client.post("/api/v1/instances/alice-vm/start", headers=auth())
    assert response.status_code == 200
    assert calls == [["virsh", "start", "alice-domain"]]


def test_stop_is_graceful_and_retains_storage(monkeypatch) -> None:
    calls = []
    monkeypatch.setattr(main, "run_command", lambda args, timeout=20: calls.append(args) or "")
    response = client.post("/api/v1/instances/alice-vm/stop", headers=auth())
    assert response.status_code == 200
    assert calls == [["virsh", "shutdown", "alice-domain"]]
    assert response.json()["storage"] == "persistent"


class FakeEmuly:
    def __init__(self):
        self.calls = []
        self.api_key = ""

    def get_phone(self, phone_id):
        self.calls.append(("get", phone_id))
        return {
            "id": phone_id, "state": "running", "android_state": "ready",
            "browser_url": "https://emuly.xyz/app/phones/phone-demo",
        }

    def start_phone(self, phone_id):
        self.calls.append(("start", phone_id))
        return {"status": "starting"}

    def stop_phone(self, phone_id):
        self.calls.append(("stop", phone_id))
        return {"status": "stopping"}

    def install_apk(self, phone_id, apk_path):
        self.calls.append(("install", phone_id))
        return {"installed": True, "operation_id": "op-demo", "stage": "succeeded"}


def test_emuly_provider_status_and_lifecycle(monkeypatch):
    fake = FakeEmuly()
    fake.api_key = "emk_test"
    monkeypatch.setattr(main, "PROVIDER", "emuly")
    monkeypatch.setattr(main, "EMULY_CLIENT", fake)
    main.INSTANCES["alice-vm"]["phone_id"] = "phone-demo"

    status_response = client.get("/api/v1/instances/alice-vm", headers=auth())
    assert status_response.status_code == 200
    body = status_response.json()
    assert body["state"] == "ONLINE"
    assert body["android_boot_completed"] is True
    assert body["browser_url"] == "https://emuly.xyz/app/phones/phone-demo"
    assert body["capabilities"]["camera"] is False
    assert body["capabilities"]["microphone"] is False

    start_response = client.post("/api/v1/instances/alice-vm/start", headers=auth())
    stop_response = client.post("/api/v1/instances/alice-vm/stop", headers=auth())
    assert start_response.status_code == 200
    assert stop_response.status_code == 200
    assert ("start", "phone-demo") in fake.calls
    assert ("stop", "phone-demo") in fake.calls


def test_emuly_provider_requires_phone_id(monkeypatch):
    monkeypatch.setattr(main, "PROVIDER", "emuly")
    main.INSTANCES["broken-vm"] = {"owner": "alice", "domain": "unused-domain"}
    response = client.get("/api/v1/instances/broken-vm", headers=auth())
    assert response.status_code == 503



class FakeCredentialConnection:
    def __init__(self, key):
        self.key = key

    def __enter__(self):
        return self

    def __exit__(self, *args):
        return False

    def execute(self, query, params):
        class Result:
            def fetchone(inner_self):
                return (main.Fernet.generate_key(),)
        return Result()


def test_emuly_device_signin_is_exchanged_and_persisted(monkeypatch, tmp_path):
    class FakeAuthEmuly(FakeEmuly):
        def start_device_signin(self):
            return {
                "device_code": "private-device-code",
                "verification_uri_complete": "https://emuly.xyz/link?code=ABCD-1234",
                "interval": 5,
                "expires_in": 600,
            }

        def poll_device_signin(self, device_code):
            assert device_code == "private-device-code"
            return {"authorized": True, "key": "emk_test-secret", "expires_at": "later"}

    fake = FakeAuthEmuly()
    monkeypatch.setattr(main, "PROVIDER", "emuly")
    monkeypatch.setattr(main, "EMULY_CLIENT", fake)
    monkeypatch.setattr(main, "durable_token_storage_ready", lambda: True)
    monkeypatch.setattr(main, "EMULY_ENCRYPTION_KEY", main.Fernet.generate_key().decode())
    monkeypatch.setattr(main, "persist_emuly_key", lambda key: setattr(fake, "persisted_key", key))
    monkeypatch.setattr(main, "read_emuly_key", lambda: "emk_test-secret")

    start = client.post("/api/v1/emuly/auth/start", headers=auth())
    assert start.status_code == 200
    body = start.json()
    assert body["state"] == "approval_required"
    assert body["verification_url"].startswith("https://emuly.xyz/link?")
    assert "device_code" not in body

    poll = client.post(f"/api/v1/emuly/auth/{body['session_id']}/poll", headers=auth())
    assert poll.status_code == 200
    assert poll.json()["state"] == "authorized"
    assert fake.api_key == "emk_test-secret"
    assert fake.persisted_key == "emk_test-secret"


def test_emuly_auth_status_reports_missing_durable_storage(monkeypatch):
    fake = FakeEmuly()
    monkeypatch.setattr(main, "PROVIDER", "emuly")
    monkeypatch.setattr(main, "EMULY_CLIENT", fake)
    monkeypatch.setattr(main, "SUPABASE_URL", "")
    monkeypatch.setattr(main, "SUPABASE_ANON_KEY", "")
    monkeypatch.setattr(main, "SUPABASE_STORAGE_KEY", "")
    monkeypatch.setattr(main, "EMULY_ENCRYPTION_KEY", "")
    response = client.get("/api/v1/emuly/auth/status", headers=auth())
    assert response.status_code == 200
    assert response.json()["state"] == "not_authorized"
    assert response.json()["durable_token_storage_ready"] is False


def test_emuly_auth_refuses_to_start_without_durable_storage(monkeypatch):
    fake = FakeEmuly()
    monkeypatch.setattr(main, "PROVIDER", "emuly")
    monkeypatch.setattr(main, "EMULY_CLIENT", fake)
    monkeypatch.setattr(main, "durable_token_storage_ready", lambda: False)
    response = client.post("/api/v1/emuly/auth/start", headers=auth())
    assert response.status_code == 503


def test_emuly_device_signin_session_is_owner_scoped(monkeypatch):
    fake = FakeEmuly()
    monkeypatch.setattr(main, "PROVIDER", "emuly")
    monkeypatch.setattr(main, "EMULY_CLIENT", fake)
    main.EMULY_AUTH_SESSIONS["alice-session"] = {
        "owner": "alice", "device_code": "hidden", "interval": 5,
        "expires_at": 9999999999, "last_poll": 0,
    }
    response = client.post("/api/v1/emuly/auth/alice-session/poll", headers=auth("other-secret"))
    assert response.status_code == 404
