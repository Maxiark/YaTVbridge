from __future__ import annotations

from typing import Any
from urllib.parse import urlencode

import aiohttp


class TVBridgeError(Exception):
    """Base error for TVBridge API."""


class TVBridgeClient:
    """Async HTTP client for TVBridge Android app."""

    def __init__(
        self,
        session: aiohttp.ClientSession,
        base_url: str,
        token: str = "",
    ) -> None:
        self._session = session
        self.base_url = base_url.rstrip("/")
        self._token = token.strip()

    def _headers(self) -> dict[str, str]:
        if self._token:
            return {"X-Token": self._token}
        return {}

    async def _request(self, path: str, params: dict[str, Any] | None = None) -> dict[str, Any]:
        url = f"{self.base_url}{path}"
        if params:
            url = f"{url}?{urlencode(params)}"
        timeout = aiohttp.ClientTimeout(total=8)
        try:
            async with self._session.get(url, headers=self._headers(), timeout=timeout) as resp:
                if resp.status == 401:
                    raise TVBridgeError("invalid_auth")
                data = await resp.json(content_type=None)
                if resp.status >= 400 or not data.get("ok", True):
                    raise TVBridgeError(data.get("error") or data.get("message") or f"HTTP {resp.status}")
                return data
        except TVBridgeError:
            raise
        except Exception as err:
            raise TVBridgeError(f"cannot_connect: {err}") from err

    async def get_status(self) -> dict[str, Any]:
        return await self._request("/api/status")

    async def get_apps(self) -> list[dict[str, str]]:
        data = await self._request("/api/apps")
        return list(data.get("apps", []))

    async def get_commands(self) -> list[dict[str, str]]:
        data = await self._request("/api/commands")
        return list(data.get("commands", []))

    async def run_command(self, slug: str) -> dict[str, Any]:
        return await self._request(f"/run/{slug}")

    async def launch_app(self, package: str) -> dict[str, Any]:
        return await self._request("/launch", {"pkg": package})

    async def send_media(self, key: str) -> dict[str, Any]:
        return await self._request("/media", {"key": key})

    async def send_volume(self, action: str, level: int | None = None) -> dict[str, Any]:
        params: dict[str, Any] = {"action": action}
        if level is not None:
            params["level"] = level
        return await self._request("/volume", params)
