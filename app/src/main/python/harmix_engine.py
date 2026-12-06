import json
import os
import tempfile
import threading
import time

import yt_dlp

# ---------------------------------------------------------------------------
# Stream URL cache
#
# yt-dlp extraction is used as a resilient secondary fallback when pure-Kotlin
# InnerTube direct clients need JS signature deciphering or TV auth fallback.
# ---------------------------------------------------------------------------
_CACHE = {}
_CACHE_LOCK = threading.Lock()
_CACHE_TTL_SECONDS = 3 * 60 * 60
_CACHE_MAX_ENTRIES = 200
_COOKIE_LOCK = threading.Lock()
_COOKIE_FILE_PATH = os.path.join(tempfile.gettempdir(), "harmix_yt_cookies.txt")

_BASE_OPTS = {
    "quiet": True,
    "no_warnings": True,
    "noplaylist": True,
    "skip_download": True,
    "socket_timeout": 15,
    "retries": 2,
    "format": "bestaudio[ext=m4a][protocol^=http]/bestaudio[protocol^=http]/bestaudio/best",
}

# Fast path: cipher-free VR/TV/iOS clients that skip the broken web webpage path.
_FAST_EXTRACTOR_ARGS = {
    "youtube": {
        "player_client": ["android_vr", "tv_simply", "ios"],
        "player_skip": ["webpage"],
        "skip": ["dash", "translated_subs"],
    }
}

# Authenticated fallback: TV & mobile web clients work cleanly with user cookies.
_AUTH_EXTRACTOR_ARGS = {
    "youtube": {
        "player_client": ["tv_downgraded", "tv", "mweb", "web_safari"],
        "skip": ["dash", "translated_subs"],
    }
}

# Unauthenticated fallback: embedded TV & mobile web (avoids web new_player_ytcfg bug).
_SAFE_EXTRACTOR_ARGS = {
    "youtube": {
        "player_client": ["tv_embedded", "tv", "mweb"],
        "skip": ["dash", "translated_subs"],
    }
}


def _watch_url(video_id):
    return video_id if video_id.startswith("http") else f"https://www.youtube.com/watch?v={video_id}"


def _write_netscape_cookies(cookie_header: str):
    """Writes a standard Cookie header string to a Netscape cookies.txt file for yt-dlp."""
    if not cookie_header or not cookie_header.strip():
        return None
    lines = ["# Netscape HTTP Cookie File\n"]
    expiry = str(int(time.time()) + 365 * 24 * 60 * 60)
    for part in cookie_header.split(";"):
        piece = part.strip()
        if "=" not in piece:
            continue
        name, value = piece.split("=", 1)
        name = name.strip()
        value = value.strip()
        if not name:
            continue
        secure = "TRUE" if name.startswith("__Secure-") or "SAPI" in name else "FALSE"
        lines.append(f".youtube.com\tTRUE\t/\t{secure}\t{expiry}\t{name}\t{value}\n")
    if len(lines) <= 1:
        return None
    with _COOKIE_LOCK:
        with open(_COOKIE_FILE_PATH, "w", encoding="utf-8") as fh:
            fh.writelines(lines)
    return _COOKIE_FILE_PATH


def _cache_get(key):
    with _CACHE_LOCK:
        entry = _CACHE.get(key)
        if not entry:
            return None
        if entry["expiresAt"] <= time.time():
            _CACHE.pop(key, None)
            return None
        return entry["payload"]


def _cache_put(key, payload):
    with _CACHE_LOCK:
        if len(_CACHE) >= _CACHE_MAX_ENTRIES:
            oldest = min(_CACHE, key=lambda k: _CACHE[k]["expiresAt"])
            _CACHE.pop(oldest, None)
        _CACHE[key] = {"payload": payload, "expiresAt": time.time() + _CACHE_TTL_SECONDS}


def _pick_stream(info):
    """Returns (url, http_headers, is_hls) preferring direct progressive audio over HLS."""
    top_headers = info.get("http_headers") or {}
    direct_url = info.get("url")
    if direct_url and ".m3u8" not in direct_url:
        return direct_url, top_headers, False

    candidates = info.get("requested_formats") or info.get("formats") or []
    progressive_audio = [
        f for f in candidates
        if f.get("url")
        and ".m3u8" not in f.get("url", "")
        and f.get("protocol") in ("https", "http", None)
        and f.get("acodec") not in (None, "none")
        and f.get("vcodec") in (None, "none")
    ]
    if progressive_audio:
        best = max(progressive_audio, key=lambda f: f.get("abr") or f.get("tbr") or 0)
        return best.get("url"), (best.get("http_headers") or top_headers), False

    progressive_any = [
        f for f in candidates
        if f.get("url")
        and ".m3u8" not in f.get("url", "")
        and f.get("protocol") in ("https", "http", None)
        and f.get("acodec") not in (None, "none")
    ]
    if progressive_any:
        best = max(progressive_any, key=lambda f: f.get("abr") or f.get("tbr") or 0)
        return best.get("url"), (best.get("http_headers") or top_headers), False

    if direct_url:
        return direct_url, top_headers, (".m3u8" in direct_url)

    if candidates:
        best = max(candidates, key=lambda f: f.get("abr") or f.get("tbr") or 0)
        url = best.get("url")
        if url:
            return url, (best.get("http_headers") or top_headers), (".m3u8" in url)

    return None, {}, False


def _extract(url, extractor_args, cookie_path=None):
    opts = dict(_BASE_OPTS)
    opts["extractor_args"] = extractor_args
    if cookie_path:
        opts["cookiefile"] = cookie_path
    with yt_dlp.YoutubeDL(opts) as ydl:
        return ydl.extract_info(url, download=False)


def get_audio_url(video_id: str, cookie: str = "") -> str:
    """Resolve a playable audio URL with headers, using cookies when signed in."""
    url = _watch_url(video_id)
    cache_key = f"{url}|auth={1 if cookie else 0}"

    cached = _cache_get(cache_key)
    if cached:
        return cached

    cookie_path = None
    if cookie:
        try:
            cookie_path = _write_netscape_cookies(cookie)
        except Exception:
            cookie_path = None

    attempts = []
    if cookie_path:
        attempts.append((_AUTH_EXTRACTOR_ARGS, cookie_path))
    attempts.append((_FAST_EXTRACTOR_ARGS, None))
    attempts.append((_SAFE_EXTRACTOR_ARGS, cookie_path))

    last_error = None
    for extractor_args, cpath in attempts:
        try:
            info = _extract(url, extractor_args, cookie_path=cpath)
            direct_url, headers, is_hls = _pick_stream(info)
            if not direct_url:
                last_error = ValueError("no usable audio format")
                continue
            duration = info.get("duration")
            clean_headers = {str(k): str(v) for k, v in (headers or {}).items() if v is not None}
            payload = json.dumps({
                "url": direct_url,
                "durationSeconds": int(duration) if duration else None,
                "title": info.get("title"),
                "uploader": info.get("uploader") or info.get("channel"),
                "userAgent": clean_headers.get("User-Agent"),
                "httpHeaders": clean_headers,
                "isHls": bool(is_hls),
            })
            _cache_put(cache_key, payload)
            return payload
        except Exception as error:  # noqa: BLE001 - fall through to next client
            last_error = error

    raise RuntimeError(f"Could not extract audio for {url}: {last_error}")


def invalidate_cache(video_id: str) -> str:
    url = _watch_url(video_id)
    with _CACHE_LOCK:
        for k in list(_CACHE.keys()):
            if k.startswith(url):
                _CACHE.pop(k, None)
    return "ok"


def prefetch_audio_url(video_id: str, cookie: str = "") -> str:
    """Warm the cache for an upcoming track. Never raises."""
    try:
        get_audio_url(video_id, cookie)
        return "ok"
    except Exception as error:  # noqa: BLE001
        return f"failed: {error}"


def clear_cache() -> str:
    with _CACHE_LOCK:
        _CACHE.clear()
    return "ok"


def search(query: str) -> str:
    opts = dict(_BASE_OPTS)
    opts["extractor_args"] = _FAST_EXTRACTOR_ARGS
    opts["extract_flat"] = True
    opts.pop("format", None)

    with yt_dlp.YoutubeDL(opts) as ydl:
        info = ydl.extract_info(f"ytsearch10:{query}", download=False)
        entries = info.get("entries") or []

        results = []
        for entry in entries:
            if not entry:
                continue

            video_id = entry.get("id", "")
            webpage_url = entry.get("url") or entry.get("webpage_url") or (
                f"https://www.youtube.com/watch?v={video_id}" if video_id else ""
            )
            if not webpage_url:
                continue

            thumbnail = entry.get("thumbnail")
            if not thumbnail:
                thumbnails = entry.get("thumbnails") or []
                if thumbnails:
                    thumbnail = thumbnails[-1].get("url")

            results.append({
                "title": entry.get("title", "Unknown title"),
                "url": webpage_url,
                "thumbnailUrl": thumbnail,
                "uploader": entry.get("uploader") or entry.get("channel") or "",
            })

        return json.dumps(results)
