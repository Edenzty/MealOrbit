"""Fetch pinned official portable Erlang/RabbitMQ assets and verify release SHA-256."""
import hashlib
import json
from pathlib import Path
import subprocess
import zipfile

ROOT = Path(__file__).resolve().parents[2]
TOOLS = ROOT / ".tools"
ASSETS = [
    {"name": "erlang", "file": "otp_win64_27.3.4.20.zip", "url": "https://github.com/erlang/otp/releases/download/OTP-27.3.4.20/otp_win64_27.3.4.20.zip", "sha256": "029505327f29565c40395a3719f5ca0e3b5b8fe72b2f2fabdfb12766068f63d0"},
    {"name": "rabbitmq", "file": "rabbitmq-server-windows-4.4.1.zip", "url": "https://github.com/rabbitmq/rabbitmq-server/releases/download/v4.4.1/rabbitmq-server-windows-4.4.1.zip", "sha256": "510769c9e0c82e8a86eeb3979d4fcebc3668f332e5dc0cca955b301a2e84fab4"},
]

for asset in ASSETS:
    base = TOOLS / asset["name"]
    base.mkdir(parents=True, exist_ok=True)
    archive = base / asset["file"]
    if not archive.exists() or hashlib.sha256(archive.read_bytes()).hexdigest() != asset["sha256"]:
        subprocess.run(["curl.exe", "--fail", "--location", "--connect-timeout", "20", "--max-time", "420", "--retry", "1", "--output", str(archive), asset["url"]], check=True)
    assert hashlib.sha256(archive.read_bytes()).hexdigest() == asset["sha256"], "Release checksum mismatch"
    with zipfile.ZipFile(archive) as z:
        assert all(not Path(n).is_absolute() and ".." not in Path(n).parts for n in z.namelist())
        z.extractall(base)
    print(json.dumps({"asset": asset["file"], "verified_sha256": asset["sha256"], "directory": str(base)}), flush=True)
