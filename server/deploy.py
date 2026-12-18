#!/usr/bin/env python3
"""Deploy Điều Khiển Xa worker lên Cloudflare.

Sao chép cơ chế từ ~/workspace/custom-connectors/custom.cloudflare/bin/cf.py
(lệnh deploy-ledger / deploy-ledger2 + subdomain). API token không nằm ở đây:
dynamic_credentials chèn surrogate và Muse thay bằng credential thật trên
request đã được phê duyệt tới api.cloudflare.com.

Cách dùng:
  python3 deploy.py --first    lần đầu: kèm migration v1 đăng ký RelayRoom
  python3 deploy.py            các lần sau: không migration
Cả hai đều bật subdomain workers.dev sau khi upload.
Địa chỉ sau deploy: https://dieu-khien-xa.nguyenhailinh140101.workers.dev
"""
import json
import os
import sys
import urllib.request

sys.path.insert(0, "/opt/muse/skills/custom-connector-setup/bin")
from dynamic_credentials import add_surrogate_to_request, read_json_response

BASE = "https://api.cloudflare.com/client/v4"
HOSTS = ["api.cloudflare.com"]
SCRIPT = "dieu-khien-xa"


class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, *args):
        raise RuntimeError("redirect refused, verify the endpoint")


def call(method, path, body=None, headers=None, raw=False):
    data = None
    hdrs = dict(headers or {})
    if body is not None and not raw:
        data = json.dumps(body).encode("utf-8")
        hdrs["Content-Type"] = "application/json"
    elif raw:
        data = body
    req = urllib.request.Request(BASE + path, data=data, headers=hdrs, method=method)
    add_surrogate_to_request(req, "custom.cloudflare", allowed_hosts=HOSTS)
    try:
        with urllib.request.build_opener(NoRedirect()).open(req, timeout=60) as resp:
            return read_json_response(resp)
    except urllib.error.HTTPError as err:
        detail = err.read().decode("utf-8", "replace")[:800]
        raise RuntimeError(f"HTTP {err.code} for {method} {path}: {detail}") from None


def account_id():
    res = call("GET", "/accounts")
    accounts = res.get("result") or []
    if not accounts:
        raise RuntimeError("no accounts returned")
    return accounts[0]["id"]


def deploy(first):
    path = os.path.join(os.path.dirname(os.path.abspath(__file__)), "worker.mjs")
    with open(path, "rb") as fh:
        code = fh.read()
    metadata = {
        "main_module": "worker.mjs",
        "compatibility_date": "2024-11-01",
        "bindings": [
            {"name": "RELAY_DO", "type": "durable_object_namespace",
             "class_name": "RelayRoom"},
        ],
    }
    if first:
        metadata["migrations"] = {"new_tag": "v1",
                                  "new_sqlite_classes": ["RelayRoom"]}
    boundary = "----cfdeploy7f3a9b"
    parts = []
    parts.append(
        f"--{boundary}\r\nContent-Disposition: form-data; name=\"metadata\"\r\n"
        f"Content-Type: application/json\r\n\r\n".encode()
        + json.dumps(metadata).encode() + b"\r\n"
    )
    parts.append(
        f"--{boundary}\r\nContent-Disposition: form-data; name=\"worker.mjs\"; "
        f"filename=\"worker.mjs\"\r\nContent-Type: application/javascript+module\r\n\r\n".encode()
        + code + b"\r\n"
    )
    parts.append(f"--{boundary}--\r\n".encode())
    body = b"".join(parts)
    acct = account_id()
    res = call(
        "PUT",
        f"/accounts/{acct}/workers/scripts/{SCRIPT}",
        body=body,
        headers={"Content-Type": f"multipart/form-data; boundary={boundary}"},
        raw=True,
    )
    print(json.dumps(res, ensure_ascii=False))
    res = call("POST", f"/accounts/{acct}/workers/scripts/{SCRIPT}/subdomain",
               {"enabled": True, "previews_enabled": False})
    print(json.dumps(res, ensure_ascii=False))


def main():
    args = sys.argv[1:]
    if args not in ([], ["--first"]):
        print(__doc__)
        return 1
    deploy(first=bool(args))
    return 0


if __name__ == "__main__":
    sys.exit(main())
