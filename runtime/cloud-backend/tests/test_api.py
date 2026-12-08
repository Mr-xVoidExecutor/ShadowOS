from fastapi.testclient import TestClient

from app import main

client = TestClient(main.app)


def auth(token: str = "test-secret") -> dict[str, str]:
    return {"Authorization": f"Bearer {token}"}


def setup_function() -> None:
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
