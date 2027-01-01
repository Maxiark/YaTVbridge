from __future__ import annotations

import logging

from homeassistant.components.media_player import (
    MediaPlayerDeviceClass,
    MediaPlayerEntity,
    MediaPlayerEntityFeature,
    MediaPlayerState,
)
from homeassistant.config_entries import ConfigEntry
from homeassistant.core import HomeAssistant
from homeassistant.helpers.device_registry import DeviceInfo
from homeassistant.helpers.entity_platform import AddEntitiesCallback

from .api import TVBridgeClient, TVBridgeError
from .const import CONF_APP_LABELS, CONF_SELECTED_APPS, DOMAIN

_LOGGER = logging.getLogger(__name__)


async def async_setup_entry(
    hass: HomeAssistant,
    entry: ConfigEntry,
    async_add_entities: AddEntitiesCallback,
) -> None:
    """Create a media_player entity for TVBridge."""
    data = hass.data[DOMAIN][entry.entry_id]
    client: TVBridgeClient = data["client"]
    device_name: str = data["name"]
    commands: list[dict[str, str]] = data["commands"]

    sources: dict[str, str] = {}
    for cmd in commands:
        if cmd.get("type") == "launch" and cmd.get("target"):
            sources[cmd.get("name") or cmd["slug"]] = cmd["target"]

    selected_apps: list[str] = list(entry.options.get(CONF_SELECTED_APPS, []))
    app_labels: dict[str, str] = dict(entry.options.get(CONF_APP_LABELS, {}))
    for pkg in selected_apps:
        label = app_labels.get(pkg, pkg)
        if label not in sources:
            sources[label] = pkg

    device_info = DeviceInfo(
        identifiers={(DOMAIN, entry.entry_id)},
        name=device_name,
        manufacturer="TVBridge",
        model="Android TV / YaOS X",
    )

    async_add_entities([TVBridgeMediaPlayer(client, entry.entry_id, device_info, sources)])


class TVBridgeMediaPlayer(MediaPlayerEntity):
    """Lightweight media_player entity backed by TVBridge HTTP API."""

    _attr_has_entity_name = True
    _attr_name = None
    _attr_device_class = MediaPlayerDeviceClass.TV
    _attr_supported_features = (
        MediaPlayerEntityFeature.PAUSE
        | MediaPlayerEntityFeature.PLAY
        | MediaPlayerEntityFeature.STOP
        | MediaPlayerEntityFeature.NEXT_TRACK
        | MediaPlayerEntityFeature.PREVIOUS_TRACK
        | MediaPlayerEntityFeature.VOLUME_STEP
        | MediaPlayerEntityFeature.VOLUME_MUTE
        | MediaPlayerEntityFeature.SELECT_SOURCE
    )

    def __init__(
        self,
        client: TVBridgeClient,
        entry_id: str,
        device_info: DeviceInfo,
        sources: dict[str, str],
    ) -> None:
        self._client = client
        self._sources = sources
        self._attr_unique_id = f"{entry_id}_media_player"
        self._attr_device_info = device_info
        self._attr_source_list = list(sources.keys())
        self._attr_state = MediaPlayerState.ON

    async def async_update(self) -> None:
        try:
            await self._client.get_status()
            self._attr_state = MediaPlayerState.ON
        except TVBridgeError:
            self._attr_state = MediaPlayerState.OFF

    async def async_media_play_pause(self) -> None:
        await self._client.send_media("play_pause")

    async def async_media_play(self) -> None:
        await self._client.send_media("play")

    async def async_media_pause(self) -> None:
        await self._client.send_media("pause")

    async def async_media_stop(self) -> None:
        await self._client.send_media("stop")

    async def async_media_next_track(self) -> None:
        await self._client.send_media("next")

    async def async_media_previous_track(self) -> None:
        await self._client.send_media("prev")

    async def async_volume_up(self) -> None:
        await self._client.send_volume("up")

    async def async_volume_down(self) -> None:
        await self._client.send_volume("down")

    async def async_mute_volume(self, mute: bool) -> None:
        await self._client.send_volume("mute")

    async def async_select_source(self, source: str) -> None:
        pkg = self._sources.get(source)
        if pkg:
            await self._client.launch_app(pkg)
            self._attr_source = source
