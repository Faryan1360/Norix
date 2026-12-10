#!/usr/bin/env python3
"""
Norix Managed Telegram Bot Collector (Server-Side / GitHub Actions Only).
NEVER embed TELEGRAM_BOT_TOKEN or ADMIN_TELEGRAM_ID inside the Android APK.

Reads messages sent ONLY by ADMIN_TELEGRAM_ID to your private Telegram bot,
validates & health-checks every config, prunes dead nodes, and writes the clean
(optionally AES-256-GCM encrypted) output to managed-feed/managed_configs.json.
"""

from __future__ import annotations

import base64
from concurrent.futures import ThreadPoolExecutor, as_completed
import hashlib
import ipaddress
import json
import os
from pathlib import Path
import re
import socket
import ssl
import sys
import time
import urllib.parse
import urllib.request

try:
    from cryptography.hazmat.primitives.ciphers.aead import AESGCM  # type: ignore
except ImportError:
    AESGCM = None  # Optional when MANAGED_FEED_KEY is empty


SUPPORTED_SCHEMES = (
    "vless://",
    "vmess://",
    "trojan://",
    "tuic://",
    "hy2://",
    "hysteria2://",
    "ss://",
    "wg://",
    "wireguard://",
    "warp://",
)

SCHEME_REGEX = re.compile(
    r"(?:vless|vmess|trojan|tuic|hy2|hysteria2|ss|wg|wireguard|warp)://[^\s<>\"'`]+",
    re.IGNORECASE,
)

MAX_ACTIVE_CONFIGS = 50
ROOT_DIR = Path(__file__).resolve().parent.parent
FEED_PATH = ROOT_DIR / "managed-feed" / "managed_configs.json"
SEED_PATH = Path(__file__).resolve().parent / "seed_configs.txt"
OFFSET_PATH = Path(__file__).resolve().parent / ".bot_offset"


def tg_api(token: str, method: str, payload: dict | None = None) -> dict:
    url = f"https://api.telegram.org/bot{token}/{method}"
    data = None
    headers = {"User-Agent": "NorixManagedBot/1.0"}
    if payload is not None:
        data = json.dumps(payload).encode("utf-8")
        headers["Content-Type"] = "application/json"
    req = urllib.request.Request(url, data=data, headers=headers)
    with urllib.request.urlopen(req, timeout=20) as resp:
        return json.loads(resp.read().decode("utf-8"))


def send_admin_reply(token: str, admin_id: int, text: str) -> None:
    try:
        tg_api(token, "sendMessage", {"chat_id": admin_id, "text": text})
    except Exception as exc:
        print(f"Warning: failed to notify admin: {exc}", file=sys.stderr)


def is_public_host(host: str) -> bool:
    h = host.strip().strip("[]").lower()
    if not h or h in ("localhost", "ip6-localhost") or h.endswith(".local") or h.endswith(".ir"):
        return False
    try:
        ip = ipaddress.ip_address(h)
        return not (
            ip.is_private
            or ip.is_loopback
            or ip.is_link_local
            or ip.is_multicast
            or ip.is_reserved
            or ip.is_unspecified
        )
    except ValueError:
        return "." in h and ".." not in h and not any(c.isspace() for c in h)


def decode_b64_text(raw: str) -> str:
    padded = raw.strip() + "=" * (-len(raw.strip()) % 4)
    return base64.urlsafe_b64decode(padded.encode("utf-8")).decode("utf-8", errors="ignore")


def parse_and_validate(uri: str) -> tuple[str, str, int, bool, int] | None:
    """
    Returns (dedup_key, host, port, needs_tls_probe, security_score) or None if invalid/insecure.
    """
    u = uri.strip()
    lower = u.lower()
    if not any(lower.startswith(s) for s in SUPPORTED_SCHEMES):
        return None
    if "allowinsecure=1" in lower or "allowinsecure=true" in lower:
        return None

    if lower.startswith("vmess://"):
        try:
            body = u[8:].split("#", 1)[0].strip()
            obj = json.loads(decode_b64_text(body))
            host = str(obj.get("add", "")).strip()
            port = int(obj.get("port", 0))
            tls_val = str(obj.get("tls", "")).lower()
            if tls_val not in ("tls", "reality", "1", "true"):
                return None
            if not is_public_host(host) or not (1 <= port <= 65535):
                return None
            return (f"tcp:{host.lower()}:{port}", host, port, True, 65)
        except Exception:
            return None

    try:
        parsed = urllib.parse.urlsplit(u.replace(" ", "%20"))
        scheme = parsed.scheme.lower()
        host = (parsed.hostname or "").strip()
        port = parsed.port
    except ValueError:
        return None
    if not host or port is None or not is_public_host(host) or not (1 <= port <= 65535):
        return None

    params = dict(urllib.parse.parse_qsl(parsed.query, keep_blank_values=True))
    security = params.get("security", "").lower()
    transport = params.get("type", "").lower()
    if transport == "raw":
        transport = "tcp"
    supported_stream = {"", "tcp", "ws", "grpc", "httpupgrade", "http"}

    if scheme == "vless":
        if transport not in supported_stream:
            return None
        if security == "reality":
            if not params.get("pbk"):
                return None
            return (f"tcp:{host.lower()}:{port}", host, port, True, 100)
        if security == "tls":
            return (f"tcp:{host.lower()}:{port}", host, port, True, 80)
        return None

    if scheme == "trojan":
        if transport not in supported_stream:
            return None
        if security == "none":
            return None
        return (f"tcp:{host.lower()}:{port}", host, port, True, 80)

    if scheme in ("hy2", "hysteria2", "tuic"):
        return (f"udp:{host.lower()}:{port}", host, port, False, 92 if scheme != "tuic" else 95)

    if scheme in ("wg", "wireguard", "warp"):
        if not params.get("publickey") and not params.get("pbk"):
            return None
        return (f"udp:{host.lower()}:{port}", host, port, False, 70)

    if scheme == "ss":
        if any(weak in lower for weak in ("rc4-md5", "aes-128-cfb", "bf-cfb")):
            return None
        return (f"tcp:{host.lower()}:{port}", host, port, False, 60)

    return None


def probe_health(uri: str, host: str, port: int, needs_tls: bool, is_udp: bool) -> int | None:
    start = time.monotonic()
    try:
        resolved = socket.getaddrinfo(host, port, type=socket.SOCK_DGRAM if is_udp else socket.SOCK_STREAM)
        if not resolved:
            return None
        target_ip = resolved[0][4][0]
        if not is_public_host(target_ip):
            return None

        if is_udp:
            sock = socket.socket(resolved[0][0], socket.SOCK_DGRAM)
            try:
                sock.settimeout(2.5)
                sock.connect((target_ip, port))
                # Send a tiny harmless UDP probe to verify kernel route & DNS
                sock.send(b"\x00")
            finally:
                sock.close()
            return max(1, int((time.monotonic() - start) * 1000))

        raw_sock = socket.create_connection((target_ip, port), timeout=3.0)
        try:
            if needs_tls:
                ctx = ssl.create_default_context()
                ctx.check_hostname = False
                ctx.verify_mode = ssl.CERT_NONE  # REALITY/CDN cert SNI probe
                with ctx.wrap_socket(raw_sock, server_hostname=host):
                    pass
        finally:
            raw_sock.close()
        return max(1, int((time.monotonic() - start) * 1000))
    except Exception:
        return None


def load_existing_configs(feed_key: str) -> list[str]:
    if not FEED_PATH.exists():
        return []
    try:
        doc = json.loads(FEED_PATH.read_text(encoding="utf-8"))
        if doc.get("encrypted"):
            if not feed_key or AESGCM is None:
                print("Warning: existing feed is encrypted and key/cryptography missing.", file=sys.stderr)
                return []
            key_bytes = hashlib.sha256(feed_key.encode("utf-8")).digest()
            iv = base64.b64decode(doc["iv"])
            payload = base64.b64decode(doc["payload"])
            plain = AESGCM(key_bytes).decrypt(iv, payload, None).decode("utf-8")
            inner = json.loads(plain)
            return [str(x).strip() for x in inner.get("configs", []) if str(x).strip()]
        return [str(x).strip() for x in doc.get("configs", []) if str(x).strip()]
    except Exception as exc:
        print(f"Warning: could not read existing feed: {exc}", file=sys.stderr)
        return []


def write_feed(configs: list[str], feed_key: str) -> None:
    FEED_PATH.parent.mkdir(parents=True, exist_ok=True)
    now_ts = int(time.time())
    if feed_key:
        if AESGCM is None:
            raise RuntimeError("MANAGED_FEED_KEY is set, please install 'cryptography' package.")
        key_bytes = hashlib.sha256(feed_key.encode("utf-8")).digest()
        iv = os.urandom(12)
        inner = json.dumps({"configs": configs}, ensure_ascii=False).encode("utf-8")
        encrypted_bytes = AESGCM(key_bytes).encrypt(iv, inner, None)
        envelope = {
            "format": "norix-managed-v1",
            "encrypted": True,
            "updatedAt": now_ts,
            "count": len(configs),
            "iv": base64.b64encode(iv).decode("ascii"),
            "payload": base64.b64encode(encrypted_bytes).decode("ascii"),
        }
    else:
        envelope = {
            "format": "norix-managed-v1",
            "encrypted": False,
            "updatedAt": now_ts,
            "count": len(configs),
            "configs": configs,
        }
    FEED_PATH.write_text(json.dumps(envelope, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")


def extract_uris_from_text(text: str) -> list[str]:
    found = [m.group(0).strip().rstrip(".,;)`\"'") for m in SCHEME_REGEX.finditer(text)]
    if found:
        return found
    # Support base64-encoded subscription blocks pasted to the bot
    stripped = text.strip()
    if len(stripped) >= 24 and "://" not in stripped:
        try:
            decoded = decode_b64_text(stripped)
            return [m.group(0).strip() for m in SCHEME_REGEX.finditer(decoded)]
        except Exception:
            return []
    return []


def main() -> int:
    token = os.environ.get("TELEGRAM_BOT_TOKEN", "").strip()
    admin_id_str = os.environ.get("ADMIN_TELEGRAM_ID", "").strip()
    feed_key = os.environ.get("MANAGED_FEED_KEY", "").strip()

    if not token or not admin_id_str:
        print("TELEGRAM_BOT_TOKEN and ADMIN_TELEGRAM_ID env vars are required.", file=sys.stderr)
        return 1
    admin_id = int(admin_id_str)

    offset = 0
    if OFFSET_PATH.exists():
        try:
            offset = int(OFFSET_PATH.read_text(encoding="utf-8").strip() or "0")
        except ValueError:
            offset = 0

    existing = load_existing_configs(feed_key)
    incoming_candidates: list[str] = []
    clear_requested = False
    status_requested = False

    if SEED_PATH.exists():
        incoming_candidates.extend(extract_uris_from_text(SEED_PATH.read_text(encoding="utf-8")))

    updates_resp = tg_api(token, "getUpdates", {"offset": offset, "timeout": 2})
    if not updates_resp.get("ok"):
        print(f"Telegram API error: {updates_resp}", file=sys.stderr)
        return 1

    updates = updates_resp.get("result", [])
    max_update_id = offset - 1
    admin_msg_count = 0

    for upd in updates:
        uid = int(upd.get("update_id", 0))
        if uid > max_update_id:
            max_update_id = uid
        msg = upd.get("message") or upd.get("edited_message") or {}
        sender = msg.get("from") or {}
        # Strictly ignore any message not from the owner admin ID
        if int(sender.get("id", -1)) != admin_id:
            continue

        admin_msg_count += 1
        text = (msg.get("text") or msg.get("caption") or "").strip()
        if text.lower().startswith("/clear"):
            clear_requested = True
            existing = []
            incoming_candidates.clear()
        elif text.lower().startswith("/status"):
            status_requested = True
        elif text:
            incoming_candidates.extend(extract_uris_from_text(text))

    all_pool = [] if clear_requested else (incoming_candidates + existing)
    dedup_meta: dict[str, tuple[str, str, int, bool, int]] = {}
    rejected_security = 0
    for uri in dict.fromkeys(all_pool):
        parsed = parse_and_validate(uri)
        if parsed is None:
            rejected_security += 1
            continue
        dedup_key, host, port, needs_tls, sec_score = parsed
        prev = dedup_meta.get(dedup_key)
        if prev is None or sec_score > prev[4]:
            dedup_meta[dedup_key] = (uri, host, port, needs_tls, sec_score)

    healthy: list[tuple[int, int, str]] = []
    dead_count = 0
    with ThreadPoolExecutor(max_workers=12) as pool:
        future_map = {}
        for dkey, (uri, host, port, needs_tls, sec_score) in dedup_meta.items():
            is_udp = dkey.startswith("udp:")
            fut = pool.submit(probe_health, uri, host, port, needs_tls, is_udp)
            future_map[fut] = (sec_score, uri)

        for fut in as_completed(future_map):
            sec_score, uri = future_map[fut]
            ping = fut.result()
            if ping is not None and ping <= 2500:
                healthy.append((sec_score, ping, uri))
            else:
                dead_count += 1

    healthy.sort(key=lambda item: (-item[0], item[1]))
    final_configs = [item[2] for item in healthy[:MAX_ACTIVE_CONFIGS]]
    write_feed(final_configs, feed_key)

    if max_update_id >= offset:
        OFFSET_PATH.write_text(str(max_update_id + 1), encoding="utf-8")

    if admin_msg_count > 0 or status_requested or clear_requested:
        summary = (
            f"Norix Managed Sync:\n"
            f"• Active healthy configs: {len(final_configs)}\n"
            f"• Pruned unreachable/dead: {dead_count}\n"
            f"• Rejected insecure: {rejected_security}\n"
            f"• Encryption: {'AES-256-GCM ON' if feed_key else 'Plain JSON'}"
        )
        send_admin_reply(token, admin_id, summary)

    print(f"Managed sync complete: {len(final_configs)} healthy, {dead_count} dead, {rejected_security} rejected.")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
