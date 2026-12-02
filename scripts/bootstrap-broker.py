"""Run project-local RabbitMQ on loopback; no service, registry or global PATH changes."""
import json
import os
from pathlib import Path
import secrets
import socket
import subprocess
import time

ROOT = Path(__file__).resolve().parents[1]
TOOLS = ROOT.parent / ".tools"
RUN = ROOT / ".runtime/broker"


def alive(port):
    try:
        with socket.create_connection(("127.0.0.1", port), 1):
            return True
    except OSError:
        return False


def main():
    RUN.mkdir(parents=True, exist_ok=True)
    secret_file = ROOT / ".runtime/broker-secrets.json"
    secret = json.loads(secret_file.read_text("utf-8")) if secret_file.exists() else {"username": "takeaway", "password": secrets.token_hex(24)}
    secret_file.write_text(json.dumps(secret), encoding="utf-8")
    if alive(5678):
        print(json.dumps({"amqp": "127.0.0.1:5678", "already_running": True}))
        return
    erlang = TOOLS / "erlang"
    rabbit = TOOLS / "rabbitmq/rabbitmq_server-4.4.1"
    if not (erlang / "bin/erl.exe").exists() or not rabbit.exists():
        raise RuntimeError("Run scripts/download-broker.py first")
    config = RUN / "rabbitmq.conf"
    config.write_text("\n".join([
        "listeners.tcp.1 = 127.0.0.1:5678",
        "distribution.listener.interface = 127.0.0.1",
        "distribution.listener.port_range.min = 25678",
        "distribution.listener.port_range.max = 25678",
        "management.tcp.ip = 127.0.0.1",
        "management.tcp.port = 15678",
        "default_user = " + secret["username"], "default_pass = " + secret["password"],
        "vm_memory_high_watermark.absolute = 256MiB", "disk_free_limit.absolute = 1GB", ""]), encoding="utf-8")
    plugins = RUN / "enabled_plugins"
    plugins.write_text("[rabbitmq_management].\n", encoding="utf-8")
    env = os.environ.copy()
    env.update({"ERLANG_HOME": str(erlang), "RABBITMQ_BASE": str(RUN), "RABBITMQ_CONFIG_FILE": str(config.with_suffix("")),
                "RABBITMQ_ENABLED_PLUGINS_FILE": str(plugins), "RABBITMQ_NODENAME": "takeaway@localhost", "RABBITMQ_NODE_PORT": "5678",
                "ERL_EPMD_ADDRESS": "127.0.0.1", "ERL_EPMD_PORT": "44369", "RABBITMQ_DIST_PORT": "25678",
                "RABBITMQ_SERVER_ADDITIONAL_ERL_ARGS": "+S 2:2 +A 4", "RABBITMQ_LOGS": str(RUN / "rabbit.log")})
    proc = subprocess.Popen(["cmd.exe", "/c", str(rabbit / "sbin/rabbitmq-server.bat")], env=env, cwd=RUN,
                            stdout=open(RUN / "server.out.log", "a", encoding="utf-8"), stderr=open(RUN / "server.err.log", "a", encoding="utf-8"), creationflags=subprocess.CREATE_NO_WINDOW)
    for _ in range(100):
        if proc.poll() is not None:
            raise RuntimeError("RabbitMQ exited; inspect .runtime/broker logs")
        if alive(5678):
            state = {"pid": proc.pid, "amqp": "127.0.0.1:5678", "management": "http://127.0.0.1:15678", "version": "4.4.1", "erlang": "27.3.4.20"}
            (RUN / "state.json").write_text(json.dumps(state), encoding="utf-8")
            print(json.dumps(state))
            return
        time.sleep(.5)
    raise RuntimeError("RabbitMQ startup timed out; inspect .runtime/broker logs")


if __name__ == "__main__":
    main()
