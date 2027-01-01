from __future__ import annotations

import logging

from homeassistant.components.button import ButtonEntity
from homeassistant.config_entries import ConfigEntry
from homeassistant.core import HomeAssistant
from homeassistant.helpers.device_registry import DeviceInfo
from homeassistant.helpers.entity_platform import AddEntitiesCallback

from .api import TVBridgeClient, TVBridgeError
from .const import (
    CONF_APP_LABELS,
    CONF_IMPORT_COMMANDS,
    CONF_SELECTED_APPS,
    DOMAIN,
)

_LOGGER = logging.getLogger(__name__)


async def async_setup_entry(
    hass: HomeAssistant,
    entry: ConfigEntry,
    async_add_entities: AddEntitiesCallback,
) -> None:
    """Create button entities for TVBridge commands and selected TV apps."""
    data = hass.data[DOMAIN][entry.entry_id]
    client: TVBridgeClient = data["client"]
    device_name: str = data["name"]
    commands: list[dict[str, str]] = data["commands"]

    device_info = DeviceInfo(
        identifiers={(DOMAIN, entry.entry_id)},
        name=device_name,
        manufacturer="TVBridge",
        model="Android TV / YaOS X",
    )

    entities: list[ButtonEntity] = []
    covered_packages: set[str] = set()

    # 1. Buttons for commands configured in TVBridge Web UI
    if entry.options.get(CONF_IMPORT_COMMANDS, True):
        for cmd in commands:
            slug = cmd.get("slug", "").strip()
            if not slug:
                continue
            name = cmd.get("name") or slug
            cmd_type = cmd.get("type", "launch")
            target = cmd.get("target", "")
            if cmd_type == "launch" and target:
                covered_packages.add(target)
            entities.append(
                TVBridgeCommandButton(
                    client=client,
                    entry_id=entry.entry_id,
                    device_info=device_info,
                    slug=slug,
                    name=name,
                    cmd_type=cmd_type,
                )
            )

    # 2. Buttons for installed TV apps picked directly in HA UI
    selected_apps: list[str] = list(entry.options.get(CONF_SELECTED_APPS, []))
    app_labels: dict[str, str] = dict(entry.options.get(CONF_APP_LABELS, {}))
    for pkg in selected_apps:
        if pkg in covered_packages:
            continue
        label = app_labels.get(pkg, pkg)
        entities.append(
            TVBridgeAppButton(
                client=client,
                entry_id=entry.entry_id,
                device_info=device_info,
                package=pkg,
                app_name=label,
            )
        )

    async_add_entities(entities)


class TVBridgeCommandButton(ButtonEntity):
    """Button triggering a TVBridge /run/<slug> command."""

    _attr_has_entity_name = True

    def __init__(
        self,
        client: TVBridgeClient,
        entry_id: str,
        device_info: DeviceInfo,
        slug: str,
        name: str,
        cmd_type: str,
    ) -> None:
        self._client = client
        self._slug = slug
        self._attr_name = name
        self._attr_unique_id = f"{entry_id}_cmd_{slug}"
        self._attr_device_info = device_info
        self._attr_icon = {
            "launch": "mdi:television-play",
            "media": "mdi:play-pause",
            "volume": "mdi:volume-high",
            "home": "mdi:home",
            "url": "mdi:web",
        }.get(cmd_type, "mdi:remote-tv")

    async def async_press(self) -> None:
        try:
            await self._client.run_command(self._slug)
        except TVBridgeError as err:
            _LOGGER.error("TVBridge command '%s' failed: %s", self._slug, err)


class TVBridgeAppButton(ButtonEntity):
    """Button launching an installed TV app via /launch?pkg=..."""

    _attr_has_entity_name = True

    def __init__(
        self,
        client: TVBridgeClient,
        entry_id: str,
        device_info: DeviceInfo,
        package: str,
        app_name: str,
    ) -> None:
        self._client = client
        self._package = package
        self._attr_name = f"Открыть {app_name}"
        self._attr_unique_id = f"{entry_id}_app_{package}"
        self._attr_device_info = device_info
        self._attr_icon = "mdi:application-outline"

    async def async_press(self) -> None:
        try:
            await self._client.launch_app(self._package)
        except TVBridgeError as err:
            _LOGGER.error("TVBridge launch '%s' failed: %s", self._package, err)
